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

import android.content.Context
import android.os.Process
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dedicated multithreaded embedder, separate from the main LLM inference path.
 *
 * A fixed pool of [TextEmbedderEngine] instances runs concurrently on background threads. The pool
 * size is capped by [CpuGovernor.maxThreads] and the governor's feedback loop ([CpuGovernor
 * .awaitHeadroom]) throttles submission so sustained CPU utilization stays at or below the target
 * (90% by default). Results are returned in input order.
 */
class MultithreadedEmbedder(
  context: Context,
  private val governor: CpuGovernor = CpuGovernor(),
  poolSize: Int = defaultPoolSize(governor),
  modelAssetPath: String = TextEmbedderEngine.MODEL_ASSET_PATH,
) : AutoCloseable {
  private val engines: List<TextEmbedderEngine> =
    List(poolSize.coerceAtLeast(1)) { TextEmbedderEngine(context, modelAssetPath) }
  private val executor: ExecutorService =
    Executors.newFixedThreadPool(engines.size, BackgroundThreadFactory())

  @Volatile private var closed = false

  /** Embeds a single text using the first engine. */
  fun embed(text: String): FloatArray? = engines.first().embed(text)

  /**
   * Embeds [texts] concurrently, returning one embedding per input (null on failure) in the same
   * order. The governor is consulted before each submission to enforce the utilization ceiling.
   */
  fun embedBatch(texts: List<String>): List<FloatArray?> {
    if (closed || texts.isEmpty()) return texts.map { null }
    val futures = ArrayList<Future<FloatArray?>>(texts.size)
    texts.forEachIndexed { index, text ->
      governor.awaitHeadroom()
      val engine = engines[index % engines.size]
      futures.add(executor.submit(Callable { engine.embed(text) }))
    }
    return futures.map { future ->
      try {
        future.get()
      } catch (t: Throwable) {
        null
      }
    }
  }

  override fun close() {
    closed = true
    executor.shutdownNow()
    engines.forEach { it.close() }
  }

  companion object {
    private const val MAX_POOL_SIZE = 4

    /** Bounded pool: governor ceiling, but never more than [MAX_POOL_SIZE] model copies in RAM. */
    fun defaultPoolSize(governor: CpuGovernor): Int =
      governor.maxThreads().coerceIn(1, MAX_POOL_SIZE)
  }
}

/** Thread factory that names threads and drops them to background priority. */
private class BackgroundThreadFactory : ThreadFactory {
  private val counter = AtomicInteger(0)

  override fun newThread(runnable: Runnable): Thread =
    Thread(runnable, "vector-embedder-${counter.incrementAndGet()}").apply {
      isDaemon = true
      priority = Thread.MIN_PRIORITY
      try {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
      } catch (t: Throwable) {
        // Priority is best-effort; ignore if the platform refuses.
      }
    }
}
