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

package com.google.ai.edge.gallery.services.face

import kotlin.math.sqrt

/**
 * Pure online clustering math for ArcFace embeddings: cosine similarity, centroid update and
 * top-1 assignment with a threshold. Faces from the same photo are excluded by the caller.
 */
class FaceClusterer(private val threshold: Float = FaceDefaults.CLUSTER_THRESHOLD) {

  /** Best collection for [embedding] with similarity >= threshold, or null for a new person. */
  fun bestMatch(
    embedding: FloatArray,
    states: List<CollectionState>,
    excludeIds: Set<Long> = emptySet(),
  ): CollectionState? {
    var best: CollectionState? = null
    var bestScore = threshold
    for (state in states) {
      if (state.id in excludeIds) continue
      val score = cosine(embedding, state.centroid)
      if (score >= bestScore) {
        if (best == null || score > bestScore || state.id < best.id) {
          best = state
          bestScore = score
        }
      }
    }
    return best
  }

  /** Weighted moving average of a collection centroid after adding [embedding]. */
  fun updatedCentroid(state: CollectionState, embedding: FloatArray): FloatArray =
    mergedCentroid(state.centroid, state.count, embedding)

  companion object {
    fun cosine(a: FloatArray, b: FloatArray): Float {
      if (a.size != b.size || a.isEmpty()) return 0f
      var dot = 0f
      var na = 0f
      var nb = 0f
      for (i in a.indices) {
        dot += a[i] * b[i]
        na += a[i] * a[i]
        nb += b[i] * b[i]
      }
      val denom = sqrt(na) * sqrt(nb)
      return if (denom == 0f) 0f else dot / denom
    }

    fun normalize(values: FloatArray): FloatArray {
      var sum = 0f
      for (v in values) sum += v * v
      val norm = sqrt(sum)
      if (norm == 0f) return values
      return FloatArray(values.size) { values[it] / norm }
    }

    /** Mean of member embeddings, L2-normalized. */
    fun centroidOf(embeddings: List<FloatArray>): FloatArray {
      if (embeddings.isEmpty()) return FloatArray(0)
      val dim = embeddings[0].size
      val sum = FloatArray(dim)
      for (emb in embeddings) {
        if (emb.size != dim) continue
        for (i in 0 until dim) sum[i] += emb[i]
      }
      return normalize(sum)
    }

    /** Normalized weighted mean of an existing centroid with [count] members and a new face. */
    fun mergedCentroid(oldCentroid: FloatArray, count: Int, embedding: FloatArray): FloatArray {
      if (oldCentroid.size != embedding.size || count <= 0) return normalize(embedding.copyOf())
      val sum = FloatArray(oldCentroid.size)
      for (i in oldCentroid.indices) sum[i] = oldCentroid[i] * count + embedding[i]
      return normalize(sum)
    }

    /** Normalized weighted merge of two collection centroids by member counts. */
    fun mergeCentroids(a: CollectionState, b: CollectionState): FloatArray {
      if (a.centroid.size != b.centroid.size) {
        return normalize(a.centroid.copyOf())
      }
      if (b.count <= 0) return normalize(b.centroid.copyOf())
      if (a.count <= 0) return normalize(a.centroid.copyOf())
      val total = a.count + b.count
      val sum = FloatArray(a.centroid.size)
      for (i in sum.indices) {
        sum[i] = (a.centroid[i] * a.count + b.centroid[i] * b.count) / total
      }
      return normalize(sum)
    }
  }
}
