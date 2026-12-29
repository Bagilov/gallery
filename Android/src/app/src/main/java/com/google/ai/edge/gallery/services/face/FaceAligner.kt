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

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint

/**
 * Aligns a detected face to the ArcFace 112x112 template using the 5 keypoints (eyes, nose,
 * mouth corners). Computes a least-squares similarity transform (scale + rotation + translation).
 */
object FaceAligner {
  const val SIZE = 112

  // ArcFace reference landmarks for a 112x112 crop (x, y pairs).
  private val DST =
    floatArrayOf(
      38.2946f,
      51.6963f,
      73.5318f,
      51.5014f,
      56.0252f,
      71.7366f,
      41.5493f,
      92.3655f,
      70.7299f,
      92.2041f,
    )

  /** Builds the source-pixels to 112x112 similarity matrix from 5 keypoints. */
  fun similarityMatrix(kps: FloatArray): Matrix {
    require(kps.size >= 10) { "expected 5 keypoints" }
    var pmx = 0f
    var pmy = 0f
    var qmx = 0f
    var qmy = 0f
    for (i in 0 until 5) {
      pmx += kps[2 * i]
      pmy += kps[2 * i + 1]
      qmx += DST[2 * i]
      qmy += DST[2 * i + 1]
    }
    pmx /= 5f
    pmy /= 5f
    qmx /= 5f
    qmy /= 5f
    var aNum = 0f
    var bNum = 0f
    var den = 0f
    for (i in 0 until 5) {
      val px = kps[2 * i] - pmx
      val py = kps[2 * i + 1] - pmy
      val qx = DST[2 * i] - qmx
      val qy = DST[2 * i + 1] - qmy
      aNum += px * qx + py * qy
      bNum += px * qy - py * qx
      den += px * px + py * py
    }
    val a = if (den > 0f) aNum / den else 1f
    val b = if (den > 0f) bNum / den else 0f
    val tx = qmx - (a * pmx - b * pmy)
    val ty = qmy - (b * pmx + a * pmy)
    return Matrix().apply {
      setValues(floatArrayOf(a, -b, tx, b, a, ty, 0f, 0f, 1f))
    }
  }

  /** Warps [source] into a black 112x112 aligned crop. */
  fun align(source: Bitmap, kps: FloatArray): Bitmap {
    val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(Color.BLACK)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    canvas.drawBitmap(source, similarityMatrix(kps), paint)
    return out
  }
}
