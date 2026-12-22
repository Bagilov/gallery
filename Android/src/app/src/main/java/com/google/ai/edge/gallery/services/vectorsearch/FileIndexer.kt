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

/** Outcome of one indexing pass. */
data class IndexingStats(
  val scanned: Int,
  val indexed: Int,
  val skipped: Int,
  val removed: Int,
  val chunks: Int,
)

/**
 * Smart incremental indexing pass over a set of roots.
 *
 * A file is re-embedded only when its fingerprint (mtime, size, content hash) changed; unchanged
 * files are skipped and files that disappeared are pruned. Embedding and storage are injected so
 * the pass logic is unit-testable without a model or a database.
 */
class FileIndexer(
  private val index: VectorIndex,
  private val embed: (List<String>) -> List<FloatArray?>,
  private val roots: List<File>,
  private val chunk: (String) -> List<String> = FileChunker::chunk,
  private val now: () -> Long = System::currentTimeMillis,
) {
  /** Runs one pass and returns counts of scanned/indexed/skipped/removed files and new chunks. */
  fun runPass(maxFiles: Int = FileScanner.DEFAULT_MAX_FILES): IndexingStats {
    val files = FileScanner.scan(roots, maxFiles)
    val currentPaths = files.mapTo(HashSet()) { it.absolutePath }
    var indexed = 0
    var skipped = 0
    var chunks = 0

    for (file in files) {
      val fingerprint = FileScanner.fingerprint(file) ?: continue
      val path = file.absolutePath
      val existing = index.manifest(path)
      if (existing != null && existing.matches(fingerprint)) {
        skipped++
        continue
      }
      val text = FileScanner.readText(file) ?: continue
      val pieces = chunk(text)
      if (pieces.isEmpty()) continue
      val embeddings = embed(pieces)
      val chunkEntities =
        pieces.mapIndexedNotNull { i, piece ->
          val embedding = embeddings.getOrNull(i) ?: return@mapIndexedNotNull null
          IndexedChunk(path = path, chunkIndex = i, text = piece, embedding = embedding)
        }
      if (chunkEntities.isEmpty()) continue
      index.upsertFile(
        IndexedFile(
          path = path,
          modifiedAt = fingerprint.modifiedAt,
          sizeBytes = fingerprint.sizeBytes,
          contentHash = fingerprint.contentHash,
          chunkCount = chunkEntities.size,
          indexedAt = now(),
        ),
        chunkEntities,
      )
      indexed++
      chunks += chunkEntities.size
    }

    var removed = 0
    for (manifest in index.allManifests()) {
      if (manifest.path !in currentPaths) {
        index.removeFile(manifest.path)
        removed++
      }
    }
    return IndexingStats(files.size, indexed, skipped, removed, chunks)
  }

  private fun IndexedFile.matches(fingerprint: FileFingerprint): Boolean =
    modifiedAt == fingerprint.modifiedAt &&
      sizeBytes == fingerprint.sizeBytes &&
      contentHash == fingerprint.contentHash
}
