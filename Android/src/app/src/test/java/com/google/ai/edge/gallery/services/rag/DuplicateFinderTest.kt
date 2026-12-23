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

class DuplicateFinderTest {
  private fun item(
    id: String,
    emb: FloatArray,
    size: Long = 100,
    date: Long = 1000,
    hash: String = "",
    kind: String = "image",
    bucket: String = "",
  ) = RagItem(
    id = id,
    uri = "content://media/$id",
    kind = kind,
    title = "$id.jpg",
    dateMs = date,
    description = "",
    tags = emptyList(),
    embedding = emb,
    updatedMs = 0,
    contentHash = hash,
    sizeBytes = size,
    bucket = bucket,
  )

  @Test
  fun findGroups_groups_exact_duplicates_by_hash() {
    val a = item("a", floatArrayOf(1f, 0f), hash = "h1", size = 200)
    val b = item("b", floatArrayOf(0f, 1f), hash = "h1", size = 100)
    val c = item("c", floatArrayOf(0f, 1f), hash = "h2")
    val groups = DuplicateFinder.findGroups(listOf(a, b, c), threshold = 0.99)
    assertEquals(1, groups.size)
    assertTrue(groups[0].exact)
    assertEquals(listOf("a", "b"), groups[0].items.map { it.id })
    assertEquals(1.0, groups[0].similarity, 1e-9)
  }

  @Test
  fun findGroups_groups_near_duplicates_by_cosine_threshold() {
    val a = item("a", floatArrayOf(1f, 0f, 0f))
    val b = item("b", floatArrayOf(0.99f, 0.1f, 0f))
    val c = item("c", floatArrayOf(0f, 0f, 1f))
    val groups = DuplicateFinder.findGroups(listOf(a, b, c), threshold = 0.95)
    assertEquals(1, groups.size)
    assertTrue(!groups[0].exact)
    assertEquals(setOf("a", "b"), groups[0].items.map { it.id }.toSet())
    // Higher threshold breaks the near-duplicate pair.
    assertTrue(DuplicateFinder.findGroups(listOf(a, b, c), threshold = 0.999).isEmpty())
    // Different kinds never cluster.
    val video = item("v", floatArrayOf(1f, 0f, 0f), kind = "video")
    assertTrue(DuplicateFinder.findGroups(listOf(a, video), threshold = 0.9).isEmpty())
  }

  @Test
  fun recommendDeleteIds_keeps_largest_then_oldest() {
    val a = item("a", floatArrayOf(1f), size = 100, date = 5000, hash = "h")
    val b = item("b", floatArrayOf(1f), size = 300, date = 9000, hash = "h")
    val c = item("c", floatArrayOf(1f), size = 300, date = 1000, hash = "h")
    val group = DuplicateFinder.findGroups(listOf(a, b, c), threshold = 0.99).first()
    assertEquals(listOf("a", "b"), DuplicateFinder.recommendDeleteIds(group).sorted())
  }

  @Test
  fun recommend_protects_favorite_even_if_smaller() {
    val a = item("a", floatArrayOf(1f), size = 500, date = 1000, hash = "h", )
    val b = item("b", floatArrayOf(1f), size = 100, date = 1000, hash = "h")
    val group = DuplicateFinder.findGroups(listOf(a, b), threshold = 0.99).first()
    val withOpt = DuplicateFinder.recommendDeleteIds(group, DuplicateFinder.Options(), setOf("b"))
    assertEquals(listOf("a"), withOpt)
    val noOpt =
      DuplicateFinder.recommendDeleteIds(
        group,
        DuplicateFinder.Options(protectFavorites = false),
        setOf("b"),
      )
    assertEquals(listOf("b"), noOpt)
  }

  @Test
  fun recommend_prefers_camera_original_over_messenger_copy() {
    val original = item("orig", floatArrayOf(1f), size = 100, date = 2000, hash = "h", bucket = "Camera")
    val copy =
      item("copy", floatArrayOf(1f), size = 900, date = 1000, hash = "h", bucket = "WhatsApp Images")
    val g = DuplicateFinder.findGroups(listOf(original, copy), threshold = 0.99).first()
    assertEquals(listOf("copy"), DuplicateFinder.recommendDeleteIds(g))
    assertEquals(
      listOf("orig"),
      DuplicateFinder.recommendDeleteIds(g, DuplicateFinder.Options(preferCameraOriginals = false)),
    )
  }

  @Test
  fun recommend_prefers_higher_resolution() {
    val low =
      item("low", floatArrayOf(1f), size = 900, date = 1000, hash = "h").copy(width = 100, height = 100)
    val high =
      item("high", floatArrayOf(1f), size = 100, date = 2000, hash = "h").copy(width = 800, height = 800)
    val g = DuplicateFinder.findGroups(listOf(low, high), threshold = 0.99).first()
    assertTrue(DuplicateFinder.recommendDeleteIds(g).contains("low"))
    assertTrue(
      DuplicateFinder.recommendDeleteIds(g, DuplicateFinder.Options(preferResolution = false))
        .contains("high")
    )
  }

  @Test
  fun folderRank_classifies_buckets() {
    assertEquals(2, DuplicateFinder.folderRank("Camera"))
    assertEquals(2, DuplicateFinder.folderRank("Камера"))
    assertEquals(1, DuplicateFinder.folderRank("DCIM"))
    assertEquals(0, DuplicateFinder.folderRank("WhatsApp Images"))
  }
}
