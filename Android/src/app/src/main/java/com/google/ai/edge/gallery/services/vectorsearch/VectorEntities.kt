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

import io.objectbox.annotation.Entity
import io.objectbox.annotation.HnswIndex
import io.objectbox.annotation.Id
import io.objectbox.annotation.Index
import io.objectbox.annotation.VectorDistanceType

/** Embedding dimension produced by the bundled MediaPipe text embedder model. */
const val EMBEDDING_DIMENSIONS = 100L

/**
 * Per-file indexing manifest used for incremental change detection.
 *
 * A file is re-indexed only when its [modifiedAt], [sizeBytes] or [contentHash] differ from the
 * stored values, so unchanged files are skipped on subsequent background passes.
 */
@Entity
data class IndexedFile(
  @Id var id: Long = 0,
  @Index var path: String = "",
  var modifiedAt: Long = 0,
  var sizeBytes: Long = 0,
  var contentHash: String = "",
  var chunkCount: Int = 0,
  var indexedAt: Long = 0,
)

/**
 * A single embedded text chunk belonging to a file, indexed with an HNSW graph for approximate
 * nearest-neighbor search. [path] links the chunk back to its [IndexedFile].
 */
@Entity
data class IndexedChunk(
  @Id var id: Long = 0,
  @Index var path: String = "",
  var chunkIndex: Int = 0,
  var text: String = "",
  @HnswIndex(dimensions = EMBEDDING_DIMENSIONS, distanceType = VectorDistanceType.COSINE)
  var embedding: FloatArray? = null,
)
