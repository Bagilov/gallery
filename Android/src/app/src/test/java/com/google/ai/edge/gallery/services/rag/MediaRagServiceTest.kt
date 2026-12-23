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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRagServiceTest {
  @Test
  fun parseTagsAndDescription_parses_two_line_reply() {
    val (tags, desc) =
      MediaRagService.parseTagsAndDescription("beach, sunset, sea\nТёплый закат на море.")
    assertEquals(listOf("beach", "sunset", "sea"), tags)
    assertEquals("Тёплый закат на море.", desc)
  }

  @Test
  fun parseTagsAndDescription_strips_prefix_and_hash() {
    val (tags, _) = MediaRagService.parseTagsAndDescription("TAGS: #cat, #animal; dog")
    assertEquals(listOf("cat", "animal", "dog"), tags)
  }

  @Test
  fun parseTagsAndDescription_handles_empty() {
    val (tags, desc) = MediaRagService.parseTagsAndDescription("   ")
    assertTrue(tags.isEmpty())
    assertEquals("", desc)
  }

  @Test
  fun cosine_is_one_for_identical_and_zero_orthogonal() {
    val a = floatArrayOf(1f, 0f)
    assertEquals(1.0, MediaRagService.cosine(a, a), 1e-6)
    assertEquals(0.0, MediaRagService.cosine(a, floatArrayOf(0f, 1f)), 1e-6)
    assertEquals(0.0, MediaRagService.cosine(a, floatArrayOf(0f, 0f)), 1e-6)
  }
}
