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

/**
 * Splits document text into overlapping chunks suitable for sentence embedding.
 *
 * Chunking is word-based with a sliding window so that semantic context spanning a boundary is
 * preserved in at least one chunk. Pure and deterministic, so it is covered by JVM unit tests.
 */
object FileChunker {
  const val DEFAULT_CHUNK_WORDS = 120
  const val DEFAULT_OVERLAP_WORDS = 20
  const val MAX_CHUNKS_PER_FILE = 256

  /**
   * Returns up to [MAX_CHUNKS_PER_FILE] chunks of at most [chunkWords] words, each overlapping the
   * previous by [overlapWords] words. Blank input yields an empty list.
   */
  fun chunk(
    text: String,
    chunkWords: Int = DEFAULT_CHUNK_WORDS,
    overlapWords: Int = DEFAULT_OVERLAP_WORDS,
  ): List<String> {
    require(chunkWords > 0) { "chunkWords must be positive" }
    require(overlapWords in 0 until chunkWords) { "overlapWords must be in [0, chunkWords)" }
    val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
    if (words.isEmpty()) return emptyList()
    val step = chunkWords - overlapWords
    val chunks = mutableListOf<String>()
    var start = 0
    while (start < words.size && chunks.size < MAX_CHUNKS_PER_FILE) {
      val end = minOf(start + chunkWords, words.size)
      chunks.add(words.subList(start, end).joinToString(" "))
      if (end == words.size) break
      start += step
    }
    return chunks
  }
}
