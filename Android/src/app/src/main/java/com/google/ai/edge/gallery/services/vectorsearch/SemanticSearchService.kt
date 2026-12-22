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
import org.json.JSONArray
import org.json.JSONObject

/**
 * Query-side entry point for semantic file search: embeds the query with the bundled text model and
 * runs an HNSW nearest-neighbor search over the background-built index.
 *
 * A single query embedder is cached for the process (the model is small); the index handle is cheap
 * and opened per call on the shared store.
 */
object SemanticSearchService {
  const val DEFAULT_TOP_K = 8
  const val MAX_TOP_K = 20

  @Volatile private var cachedEmbedder: TextEmbedderEngine? = null

  /** Returns the [topK] most semantically similar indexed chunks for [query]. */
  fun search(context: Context, query: String, topK: Int = DEFAULT_TOP_K): List<VectorSearchHit> {
    if (query.isBlank()) return emptyList()
    val embedding = embedder(context).embed(query) ?: return emptyList()
    ObjectBoxVectorIndex(context).use { index ->
      return index.search(embedding, topK.coerceIn(1, MAX_TOP_K))
    }
  }

  /** Serializes hits to a JSON array string for the agent tool surface. */
  fun toJson(hits: List<VectorSearchHit>): String {
    val array = JSONArray()
    for (hit in hits) {
      array.put(
        JSONObject()
          .put("path", hit.path)
          .put("chunk", hit.chunkIndex)
          .put("similarity", hit.similarity.toDouble())
          .put("text", hit.text)
      )
    }
    return array.toString()
  }

  private fun embedder(context: Context): TextEmbedderEngine {
    cachedEmbedder?.let {
      return it
    }
    return synchronized(this) {
      cachedEmbedder ?: TextEmbedderEngine(context).also { cachedEmbedder = it }
    }
  }
}
