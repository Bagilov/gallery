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

package com.google.ai.edge.gallery.services.rag

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Regression tests for the bulk embedding float codec used when loading the media index. */
class RagStoreFloatCodecTest {
  @Test
  fun floats_round_trip_through_little_endian_bytes() {
    val values = floatArrayOf(0f, 1f, -2.5f, 0.125f, 768.25f)
    val bytes = RagStore.floatsToBytes(values)

    assertEquals(values.size * 4, bytes.size)
    assertArrayEquals(values, RagStore.bytesToFloats(bytes), 0f)
  }

  @Test
  fun bytes_are_encoded_little_endian() {
    val bytes = RagStore.floatsToBytes(floatArrayOf(1f))

    assertArrayEquals(byteArrayOf(0, 0, 0x80.toByte(), 0x3F), bytes)
  }
}
