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
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.objectbox.kotlin.boxFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device coverage for the model-backed embedder, the ObjectBox HNSW index and the end-to-end
 * semantic search path. These require the bundled model asset and the ObjectBox native library, so
 * they run as instrumented tests rather than JVM unit tests.
 */
@RunWith(AndroidJUnit4::class)
class VectorSearchInstrumentedTest {
  private val context: Context = ApplicationProvider.getApplicationContext()

  @Before
  fun clearStore() {
    val store = VectorStoreProvider.store(context)
    store.boxFor(IndexedChunk::class).removeAll()
    store.boxFor(IndexedFile::class).removeAll()
  }

  @Test
  fun embedder_produces_expected_dimension_vector() {
    TextEmbedderEngine(context).use { engine ->
      val embedding = engine.embed("the quick brown fox jumps over the lazy dog")
      assertNotNull(embedding)
      assertEquals(EMBEDDING_DIMENSIONS.toInt(), embedding!!.size)
      val norm = embedding.fold(0.0) { acc, v -> acc + v * v }
      assertTrue("embedding must be non-zero and finite, got norm=$norm", norm > 1e-6 && norm.isFinite())
    }
  }

  @Test
  fun embedder_returns_null_for_blank_text() {
    TextEmbedderEngine(context).use { engine -> assertNull(engine.embed("   ")) }
  }

  @Test
  fun index_search_returns_nearest_chunk_first() {
    val index = ObjectBoxVectorIndex(context)
    TextEmbedderEngine(context).use { engine ->
      val cats = engine.embed("cats and kittens playing with yarn")!!
      val databases = engine.embed("relational database indexing and query optimization")!!
      index.upsertFile(
        IndexedFile(path = "/docs/cats.txt", chunkCount = 1),
        listOf(IndexedChunk(path = "/docs/cats.txt", chunkIndex = 0, text = "cats", embedding = cats)),
      )
      index.upsertFile(
        IndexedFile(path = "/docs/db.txt", chunkCount = 1),
        listOf(
          IndexedChunk(path = "/docs/db.txt", chunkIndex = 0, text = "db", embedding = databases)
        ),
      )
      val query = engine.embed("a kitten chasing a ball of yarn")!!
      val hits = index.search(query, topK = 2)
      assertEquals(2, hits.size)
      assertEquals("/docs/cats.txt", hits[0].path)
      assertTrue(hits[0].similarity >= hits[1].similarity)
    }
  }

  @Test
  fun index_remove_file_clears_manifest_and_chunks() {
    val index = ObjectBoxVectorIndex(context)
    TextEmbedderEngine(context).use { engine ->
      val embedding = engine.embed("temporary note")!!
      index.upsertFile(
        IndexedFile(path = "/docs/tmp.txt", chunkCount = 1),
        listOf(IndexedChunk(path = "/docs/tmp.txt", text = "tmp", embedding = embedding)),
      )
      assertEquals(1L, index.count())
      index.removeFile("/docs/tmp.txt")
      assertEquals(0L, index.count())
      assertNull(index.manifest("/docs/tmp.txt"))
    }
  }

  @Test
  fun semanticSearch_finds_indexed_topic() {
    val index = ObjectBoxVectorIndex(context)
    TextEmbedderEngine(context).use { engine ->
      val embedding = engine.embed("meeting notes about the quarterly marketing budget")!!
      index.upsertFile(
        IndexedFile(path = "/notes/budget.txt", chunkCount = 1),
        listOf(
          IndexedChunk(
            path = "/notes/budget.txt",
            text = "meeting notes about the quarterly marketing budget",
            embedding = embedding,
          )
        ),
      )
    }
    val hits = SemanticSearchService.search(context, "how much money for advertising", topK = 1)
    assertTrue(hits.isNotEmpty())
    assertEquals("/notes/budget.txt", hits[0].path)
  }
}
