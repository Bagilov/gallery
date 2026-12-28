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
import org.junit.Test

/** Regression tests for filtering AI Gallery search hits by similarity threshold. */
class MediaRagServiceScoreFilterTest {
  private fun scored(id: String, score: Double?) =
    MediaRagService.ScoredItem(
      item =
        RagItem(
          id = id,
          uri = "content://media/$id",
          kind = "image",
          title = id,
          dateMs = 0L,
          description = "",
          tags = emptyList(),
          embedding = FloatArray(0),
          updatedMs = 0L,
        ),
      score = score,
    )

  @Test
  fun filter_keeps_items_at_or_above_threshold_in_ranking_order() {
    val items = listOf(scored("a", 0.72), scored("b", 0.55), scored("c", 0.40))

    assertEquals(listOf("a", "b"), MediaRagService.filterByScore(items, 0.55).map { it.item.id })
  }

  @Test
  fun filter_respects_limit() {
    val items = listOf(scored("a", 0.9), scored("b", 0.8), scored("c", 0.7))

    assertEquals(listOf("a", "b"), MediaRagService.filterByScore(items, 0.5, 2).map { it.item.id })
  }

  @Test
  fun filter_drops_items_without_score() {
    val items = listOf(scored("a", null), scored("b", 0.6))

    assertEquals(listOf("b"), MediaRagService.filterByScore(items, 0.5).map { it.item.id })
  }

  @Test
  fun filter_returns_empty_when_threshold_too_high() {
    val items = listOf(scored("a", 0.6))

    assertEquals(emptyList<String>(), MediaRagService.filterByScore(items, 0.8).map { it.item.id })
  }
}
