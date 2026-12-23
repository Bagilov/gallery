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

/** A group of duplicate or visually similar indexed items. */
data class DuplicateGroup(
  val key: String,
  val items: List<RagItem>,
  /** True when items were matched by identical content hash (exact copies). */
  val exact: Boolean,
  /** Pairwise cosine similarity (1.0 for exact copies). */
  val similarity: Double,
)

/**
 * Finds duplicates in the media RAG index: exact copies (identical `content_hash`) and
 * near-duplicates (photo/video embeddings with cosine similarity >= [threshold]). Pure logic,
 * unit-tested; pairwise comparison is O(n²·dim) so callers should bound the input size.
 */
object DuplicateFinder {
  const val MAX_ANALYZED_ITEMS = 3000

  /** Groups [items] into exact and near duplicate clusters; returned largest groups first. */
  fun findGroups(items: List<RagItem>, threshold: Double): List<DuplicateGroup> {
    val limited = if (items.size > MAX_ANALYZED_ITEMS) items.take(MAX_ANALYZED_ITEMS) else items
    val groups = mutableListOf<DuplicateGroup>()
    val used = mutableSetOf<String>()

    // 1. Exact duplicates by content hash.
    limited
      .filter { it.contentHash.isNotEmpty() }
      .groupBy { it.contentHash }
      .forEach { (hash, list) ->
        if (list.size > 1) {
          groups.add(
            DuplicateGroup(
              key = "hash:$hash",
              items = list.sortedByDescending { it.sizeBytes },
              exact = true,
              similarity = 1.0,
            )
          )
          used.addAll(list.map { it.id })
        }
      }

    // 2. Near duplicates via union-find over pairs with cosine >= threshold.
    val rest = limited.filter { it.id !in used }
    val n = rest.size
    if (n > 1) {
      val parent = IntArray(n) { it }
      fun find(x: Int): Int {
        var i = x
        while (parent[i] != i) {
          parent[i] = parent[parent[i]]
          i = parent[i]
        }
        return i
      }
      for (i in 0 until n) {
        for (j in i + 1 until n) {
          if (rest[i].kind != rest[j].kind) continue
          if (rest[i].embedding.isEmpty() || rest[j].embedding.isEmpty()) continue
          val sim = MediaRagService.cosine(rest[i].embedding, rest[j].embedding)
          if (sim >= threshold) {
            val a = find(i)
            val b = find(j)
            if (a != b) parent[b] = a
          }
        }
      }
      val clusters = HashMap<Int, MutableList<Int>>()
      for (i in 0 until n) clusters.getOrPut(find(i)) { mutableListOf() }.add(i)
      for ((_, indices) in clusters) {
        if (indices.size <= 1) continue
        var maxSim = 1.0
        for (a in indices.indices) for (b in a + 1 until indices.size) {
          val sim =
            MediaRagService.cosine(
              rest[indices[a]].embedding,
              rest[indices[b]].embedding,
            )
          if (sim < maxSim) maxSim = sim
        }
        val clusterItems = indices.map { rest[it] }.sortedByDescending { it.sizeBytes }
        groups.add(
          DuplicateGroup(
            key = "cluster:${clusterItems.minOf { it.id }}",
            items = clusterItems,
            exact = false,
            similarity = maxSim,
          )
        )
      }
    }
    return groups.sortedWith(compareByDescending<DuplicateGroup> { it.items.size }.thenByDescending { it.similarity })
  }

  /** Tunable criteria for the keep/delete recommendation. */
  data class Options(
    /** Never delete a MediaStore favorite; it always wins as the kept item. */
    val protectFavorites: Boolean = true,
    /** Prefer originals from the camera (Camera / DCIM folders) over messengers/screenshots. */
    val preferCameraOriginals: Boolean = true,
    /** Prefer higher resolution (width*height) over lower when choosing what to keep. */
    val preferResolution: Boolean = true,
    /** Prefer the larger file (likely fuller quality) when resolution is equal/unknown. */
    val preferLargerSize: Boolean = true,
  )

  /** Folder priority: 2 = camera originals, 1 = other DCIM, 0 = everything else. */
  internal fun folderRank(bucket: String): Int {
    val b = bucket.trim().lowercase()
    if (b.isEmpty()) return 0
    if (b.contains("camera") || b.contains("камера")) return 2
    if (b.contains("dcim")) return 1
    return 0
  }

  /**
   * AI-style recommendation: keeps the best item of the group according to [options] and returns
   * the ids of the others that can be deleted. Priority: protected favorite → camera original →
   * resolution → file size → oldest date → id.
   */
  fun recommendDeleteIds(
    group: DuplicateGroup,
    options: Options = Options(),
    favoriteIds: Set<String> = emptySet(),
  ): List<String> {
    if (group.items.size < 2) return emptyList()
    val comparator =
      compareBy<RagItem>(
        { if (options.protectFavorites && it.id in favoriteIds) 1 else 0 },
        { if (options.preferCameraOriginals) folderRank(it.bucket) else 0 },
        { if (options.preferResolution) it.width.toLong() * it.height else 0L },
        { if (options.preferLargerSize) it.sizeBytes else 0L },
        { -it.dateMs },
        { it.id },
      )
    val keep = group.items.maxWithOrNull(comparator) ?: return emptyList()
    return group.items.filter { it.id != keep.id }.map { it.id }
  }
}
