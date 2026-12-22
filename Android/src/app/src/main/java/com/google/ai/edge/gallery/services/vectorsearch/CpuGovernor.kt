/*
 * Copyright 2026 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.ai.edge.gallery.services.vectorsearch

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Adaptive throttle that keeps the embedding workload at or below a target fraction of CPU
 * utilization (default 90%), leaving headroom for the UI and the rest of the system.
 *
 * The governor combines a static ceiling on worker count ([maxThreads]) with a dynamic feedback
 * loop: [awaitHeadroom] samples recent process CPU utilization and sleeps proportionally when the
 * target is exceeded. The sampling and sleeping side effects are injected so the policy itself is
 * unit-testable without real time or /proc access.
 */
class CpuGovernor(
  private val targetUtilization: Double = DEFAULT_TARGET_UTILIZATION,
  private val cores: Int = Runtime.getRuntime().availableProcessors(),
  private val sampler: CpuSampler = ProcessCpuSampler(),
  private val sleeper: Sleeper = ThreadSleeper(),
) {
  init {
    require(targetUtilization in 0.1..1.0) { "targetUtilization must be in [0.1, 1.0]" }
    require(cores >= 1) { "cores must be positive" }
  }

  /** Static ceiling: never run more workers than this fraction of the available cores. */
  fun maxThreads(): Int = max(1, floor(cores * targetUtilization).toInt())

  /**
   * Blocks until recent CPU utilization drops to the target, sleeping in proportion to the
   * overshoot. Returns the milliseconds slept (0 when already within budget).
   */
  fun awaitHeadroom(): Long {
    val utilization = sampler.sampleUtilization(cores)
    val delayMs = computeDelayMillis(utilization, targetUtilization)
    if (delayMs > 0) sleeper.sleep(delayMs)
    return delayMs
  }

  companion object {
    const val DEFAULT_TARGET_UTILIZATION = 0.9
    private const val MAX_BACKOFF_MS = 2_000L
    private const val BASE_BACKOFF_MS = 50L

    /**
     * Pure policy: maps a measured utilization to a backoff delay. At or below target no delay;
     * above target the delay grows linearly with the overshoot, capped at [MAX_BACKOFF_MS].
     */
    fun computeDelayMillis(utilization: Double, target: Double): Long {
      if (utilization <= target) return 0L
      val overshoot = (utilization - target) / (1.0 - target).coerceAtLeast(0.01)
      return (BASE_BACKOFF_MS + overshoot * MAX_BACKOFF_MS).roundToLong().coerceAtMost(MAX_BACKOFF_MS)
    }
  }
}

/** Samples process CPU utilization as a fraction of total available core time. */
fun interface CpuSampler {
  /** Returns utilization in [0, cores] normalized to [0, 1] across [cores]. */
  fun sampleUtilization(cores: Int): Double
}

/** Injected sleep side effect. */
fun interface Sleeper {
  fun sleep(millis: Long)
}

/** Real sleeper backed by [Thread.sleep]. */
class ThreadSleeper : Sleeper {
  override fun sleep(millis: Long) {
    try {
      Thread.sleep(millis)
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
    }
  }
}

/**
 * Reads cumulative process CPU time from `/proc/self/stat` (utime + stime, in jiffies) and derives
 * utilization between successive samples. Falls back to 0 when /proc is unavailable.
 */
class ProcessCpuSampler(private val clock: () -> Long = System::nanoTime) : CpuSampler {
  private var lastCpuJiffies: Long = -1
  private var lastWallNanos: Long = -1

  override fun sampleUtilization(cores: Int): Double {
    val cpu = readProcessCpuJiffies() ?: return 0.0
    val wall = clock()
    val prevCpu = lastCpuJiffies
    val prevWall = lastWallNanos
    lastCpuJiffies = cpu
    lastWallNanos = wall
    if (prevCpu < 0 || prevWall < 0 || wall <= prevWall) return 0.0
    val jiffiesPerSecond = JIFFIES_PER_SECOND
    val cpuSeconds = (cpu - prevCpu).toDouble() / jiffiesPerSecond
    val wallSeconds = (wall - prevWall).toDouble() / 1_000_000_000.0
    return (cpuSeconds / wallSeconds / cores).coerceIn(0.0, 1.0)
  }

  private fun readProcessCpuJiffies(): Long? =
    try {
      val stat = java.io.File("/proc/self/stat").readText()
      val fields = stat.substringAfterLast(')').trim().split(' ')
      // After the comm field, index 11 = utime, 12 = stime (0-based within the remainder).
      val utime = fields.getOrNull(11)?.toLongOrNull() ?: return null
      val stime = fields.getOrNull(12)?.toLongOrNull() ?: return null
      utime + stime
    } catch (e: Exception) {
      null
    }

  private companion object {
    const val JIFFIES_PER_SECOND = 100L
  }
}
