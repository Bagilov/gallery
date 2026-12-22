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
import io.objectbox.BoxStore
import io.objectbox.kotlin.boxFor

/** A nearest-neighbor result: the source chunk plus its cosine similarity to the query. */
data class VectorSearchHit(
  val path: String,
  val chunkIndex: Int,
  val text: String,
  val similarity: Float,
)

/**
 * Persistent approximate nearest-neighbor index over embedded file chunks.
 *
 * Implementations store both the per-file manifest (for incremental indexing) and the embedded
 * chunks, and answer top-k similarity queries.
 */
interface VectorIndex : AutoCloseable {
  /** Replaces the manifest and all chunks for [IndexedFile.path] atomically. */
  fun upsertFile(file: IndexedFile, chunks: List<IndexedChunk>)

  /** Returns the [topK] most similar chunks to [queryEmbedding], most similar first. */
  fun search(queryEmbedding: FloatArray, topK: Int): List<VectorSearchHit>

  /** Returns the stored manifest for [path], or null if the file was never indexed. */
  fun manifest(path: String): IndexedFile?

  /** Returns every stored file manifest. */
  fun allManifests(): List<IndexedFile>

  /** Removes the manifest and all chunks for [path]. */
  fun removeFile(path: String)

  /** Total number of indexed chunks. */
  fun count(): Long
}

/**
 * ObjectBox-backed [VectorIndex] using an HNSW graph over the chunk embeddings.
 *
 * The store is shared process-wide via [VectorStoreProvider]; this class only owns boxes and
 * queries, so [close] releases queries but leaves the shared store open.
 */
class ObjectBoxVectorIndex(context: Context) : VectorIndex {
  private val store: BoxStore = VectorStoreProvider.store(context)
  private val fileBox = store.boxFor(IndexedFile::class)
  private val chunkBox = store.boxFor(IndexedChunk::class)

  override fun upsertFile(file: IndexedFile, chunks: List<IndexedChunk>) {
    store.runInTx {
      removeFileInternal(file.path)
      fileBox.put(file)
      if (chunks.isNotEmpty()) chunkBox.put(chunks)
    }
  }

  override fun search(queryEmbedding: FloatArray, topK: Int): List<VectorSearchHit> {
    if (queryEmbedding.isEmpty() || topK <= 0) return emptyList()
    chunkBox
      .query(IndexedChunk_.embedding.nearestNeighbors(queryEmbedding, topK))
      .build()
      .use { query ->
        return query.findWithScores().map { scored ->
          val chunk = scored.get()
          VectorSearchHit(
            path = chunk.path,
            chunkIndex = chunk.chunkIndex,
            text = chunk.text,
            similarity = 1f - scored.score.toFloat(),
          )
        }
      }
  }

  override fun manifest(path: String): IndexedFile? =
    fileBox.query(IndexedFile_.path.equal(path)).build().use { it.findFirst() }

  override fun allManifests(): List<IndexedFile> = fileBox.all

  override fun removeFile(path: String) {
    store.runInTx { removeFileInternal(path) }
  }

  override fun count(): Long = chunkBox.count()

  override fun close() {
    // Boxes are lightweight handles on the shared store; nothing process-wide to close here.
  }

  private fun removeFileInternal(path: String) {
    chunkBox.query(IndexedChunk_.path.equal(path)).build().use { it.remove() }
    fileBox.query(IndexedFile_.path.equal(path)).build().use { it.remove() }
  }
}
