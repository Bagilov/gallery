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

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileIndexerTest {
  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var root: File
  private lateinit var index: FakeIndex
  private lateinit var indexer: FileIndexer

  private val embed: (List<String>) -> List<FloatArray?> = { texts ->
    texts.map { floatArrayOf(it.length.toFloat()) }
  }

  @Before
  fun setUp() {
    root = tempFolder.newFolder("root")
    index = FakeIndex()
    indexer = FileIndexer(index, embed, listOf(root), now = { 1_000L })
  }

  @Test
  fun indexes_new_file_into_chunks() {
    File(root, "a.txt").writeText((1..300).joinToString(" ") { "w$it" })
    val stats = indexer.runPass()
    assertEquals(1, stats.indexed)
    assertEquals(1, stats.scanned)
    assertTrue(stats.chunks > 1)
    assertEquals(stats.chunks.toLong(), index.count())
    assertEquals(1_000L, index.manifest(File(root, "a.txt").absolutePath)!!.indexedAt)
  }

  @Test
  fun skips_unchanged_file_on_second_pass() {
    File(root, "a.txt").writeText("stable content here")
    indexer.runPass()
    val second = indexer.runPass()
    assertEquals(0, second.indexed)
    assertEquals(1, second.skipped)
  }

  @Test
  fun reindexes_when_content_changes() {
    val file = File(root, "a.txt")
    file.writeText("original")
    indexer.runPass()
    file.writeText("a completely different body of text")
    val second = indexer.runPass()
    assertEquals(1, second.indexed)
    assertEquals(0, second.skipped)
  }

  @Test
  fun prunes_deleted_files() {
    val file = File(root, "a.txt")
    file.writeText("temporary")
    indexer.runPass()
    assertTrue(file.delete())
    val second = indexer.runPass()
    assertEquals(1, second.removed)
    assertEquals(0L, index.count())
  }

  @Test
  fun skips_files_with_no_embeddings() {
    File(root, "a.txt").writeText("content")
    val failing = FileIndexer(index, { texts -> texts.map { null } }, listOf(root))
    val stats = failing.runPass()
    assertEquals(0, stats.indexed)
    assertEquals(0L, index.count())
  }

  private class FakeIndex : VectorIndex {
    val manifests = LinkedHashMap<String, IndexedFile>()
    val chunks = mutableListOf<IndexedChunk>()

    override fun upsertFile(file: IndexedFile, chunks: List<IndexedChunk>) {
      removeFile(file.path)
      manifests[file.path] = file
      this.chunks.addAll(chunks)
    }

    override fun search(queryEmbedding: FloatArray, topK: Int): List<VectorSearchHit> = emptyList()

    override fun manifest(path: String): IndexedFile? = manifests[path]

    override fun allManifests(): List<IndexedFile> = manifests.values.toList()

    override fun removeFile(path: String) {
      manifests.remove(path)
      chunks.removeAll { it.path == path }
    }

    override fun count(): Long = chunks.size.toLong()

    override fun close() {}
  }
}
