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

class FileChunkerTest {
  @Test
  fun blank_text_yields_no_chunks() {
    assertTrue(FileChunker.chunk("   \n  ").isEmpty())
  }

  @Test
  fun short_text_is_one_chunk() {
    val chunks = FileChunker.chunk("one two three", chunkWords = 10, overlapWords = 2)
    assertEquals(1, chunks.size)
    assertEquals("one two three", chunks[0])
  }

  @Test
  fun long_text_splits_with_overlap() {
    val text = (1..30).joinToString(" ") { "w$it" }
    val chunks = FileChunker.chunk(text, chunkWords = 10, overlapWords = 3)
    assertTrue(chunks.size > 1)
    assertTrue(chunks.all { it.split(" ").size <= 10 })
    // Consecutive chunks share the overlap window.
    val firstTail = chunks[0].split(" ").takeLast(3)
    val secondHead = chunks[1].split(" ").take(3)
    assertEquals(firstTail, secondHead)
  }

  @Test
  fun respects_max_chunks_cap() {
    val text = (1..100_000).joinToString(" ") { "w$it" }
    assertTrue(FileChunker.chunk(text).size <= FileChunker.MAX_CHUNKS_PER_FILE)
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejects_overlap_not_smaller_than_chunk() {
    FileChunker.chunk("a b c", chunkWords = 5, overlapWords = 5)
  }
}
