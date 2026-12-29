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

import android.content.Context
import android.net.Uri

/**
 * On-device face pipeline: decode -> SCRFD detect -> 5-point alignment -> ArcFace embedding.
 * Holds both ONNX sessions for the lifetime of a background indexing job.
 */
class FacePipeline(context: Context) : AutoCloseable {
  private val detector = FaceDetector(readAsset(context, FaceDefaults.DET_MODEL_ASSET))
  private val embedder = FaceEmbedder(readAsset(context, FaceDefaults.REC_MODEL_ASSET))

  /** Detects and embeds all faces of the image at [uri]; returns an empty list on decode error. */
  fun processUri(context: Context, uri: Uri): List<FaceEmbedding> {
    val bitmap = FaceBitmap.decodeScaled(context, uri, FaceDefaults.MAX_SIDE) ?: return emptyList()
    try {
      val w = bitmap.width.toFloat()
      val h = bitmap.height.toFloat()
      if (w <= 0f || h <= 0f) return emptyList()
      val out = ArrayList<FaceEmbedding>()
      for (det in detector.detect(bitmap)) {
        val crop = FaceAligner.align(bitmap, det.kps)
        try {
          val embedding = embedder.embed(crop)
          if (embedding.size != FaceDefaults.EMBEDDING_DIM) continue
          out.add(
            FaceEmbedding(
              box =
                FaceBox(
                  (det.box.x1 / w).coerceIn(0f, 1f),
                  (det.box.y1 / h).coerceIn(0f, 1f),
                  (det.box.x2 / w).coerceIn(0f, 1f),
                  (det.box.y2 / h).coerceIn(0f, 1f),
                ),
              detScore = det.detScore,
              embedding = embedding,
            )
          )
        } finally {
          crop.recycle()
        }
      }
      out.sortWith(compareBy<FaceEmbedding> { it.box.x1 }.thenBy { it.box.y1 })
      return out
    } finally {
      bitmap.recycle()
    }
  }

  override fun close() {
    runCatching { detector.close() }
    runCatching { embedder.close() }
  }

  companion object {
    private fun readAsset(context: Context, path: String): ByteArray =
      context.applicationContext.assets.open(path).use { it.readBytes() }
  }
}
