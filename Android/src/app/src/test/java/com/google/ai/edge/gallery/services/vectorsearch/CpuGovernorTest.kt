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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CpuGovernorTest {
  @Test
  fun computeDelay_is_zero_at_or_below_target() {
    assertEquals(0L, CpuGovernor.computeDelayMillis(0.5, 0.9))
    assertEquals(0L, CpuGovernor.computeDelayMillis(0.9, 0.9))
  }

  @Test
  fun computeDelay_grows_with_overshoot() {
    val small = CpuGovernor.computeDelayMillis(0.92, 0.9)
    val large = CpuGovernor.computeDelayMillis(0.99, 0.9)
    assertTrue(small > 0)
    assertTrue(large > small)
  }

  @Test
  fun computeDelay_is_capped() {
    assertEquals(2_000L, CpuGovernor.computeDelayMillis(5.0, 0.9))
  }

  @Test
  fun maxThreads_floors_fraction_of_cores() {
    assertEquals(7, CpuGovernor(cores = 8).maxThreads())
    assertEquals(1, CpuGovernor(cores = 1).maxThreads())
  }

  @Test
  fun awaitHeadroom_sleeps_only_when_over_target() {
    val slept = mutableListOf<Long>()
    val sleeper = Sleeper { slept.add(it) }

    val under = CpuGovernor(sampler = { 0.5 }, sleeper = sleeper)
    assertEquals(0L, under.awaitHeadroom())
    assertTrue(slept.isEmpty())

    val over = CpuGovernor(sampler = { 0.95 }, sleeper = sleeper)
    assertTrue(over.awaitHeadroom() > 0)
    assertEquals(1, slept.size)
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejects_invalid_target() {
    CpuGovernor(targetUtilization = 0.0)
  }
}
