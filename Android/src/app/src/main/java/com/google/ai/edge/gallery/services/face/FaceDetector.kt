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
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.util.Arrays
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** SCRFD face detector (det_500m from InsightFace buffalo_sc) running on ONNX Runtime. */
class FaceDetector(modelBytes: ByteArray) : AutoCloseable {
  private val env = OrtEnvironment.getEnvironment()
  private val session: OrtSession
  private val inputName: String

  init {
    val options = OrtSession.SessionOptions()
    options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    options.setIntraOpNumThreads(4)
    session = env.createSession(modelBytes, options)
    options.close()
    inputName = session.inputNames.first()
  }

  /**
   * Detects faces in [bitmap]. Returned boxes/keypoints are in [bitmap] pixel coordinates,
   * sorted by score after NMS; tiny faces (< [FaceDefaults.MIN_FACE_PX]) are removed.
   */
  fun detect(bitmap: Bitmap): List<FaceDetection> {
    val size = FaceDefaults.DET_SIZE
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) return emptyList()
    val scale = min(size.toFloat() / w, size.toFloat() / h)
    val nw = max(1, (w * scale).roundToInt())
    val nh = max(1, (h * scale).roundToInt())
    val resized =
      if (nw == w && nh == h) bitmap else Bitmap.createScaledBitmap(bitmap, nw, nh, true)
    val pixels = IntArray(nw * nh)
    resized.getPixels(pixels, 0, nw, 0, 0, nw, nh)
    if (resized !== bitmap) resized.recycle()
    val data = FloatArray(3 * size * size)
    Arrays.fill(data, -127.5f / 128f)
    for (y in 0 until nh) {
      val row = y * nw
      val outRow = y * size
      for (x in 0 until nw) {
        val p = pixels[row + x]
        val idx = outRow + x
        data[idx] = (((p shr 16) and 0xFF) - 127.5f) / 128f
        data[size * size + idx] = (((p shr 8) and 0xFF) - 127.5f) / 128f
        data[2 * size * size + idx] = ((p and 0xFF) - 127.5f) / 128f
      }
    }
    val raw =
      OnnxTensor.createTensor(
          env,
          FloatBuffer.wrap(data),
          longArrayOf(1, 3, size.toLong(), size.toLong()),
        )
        .use { input -> session.run(mapOf(inputName to input)).use { parseOutputs(it, size) } }
    val kept = nms(raw)
    return kept.mapNotNull { det ->
      val x1 = (det.box[0] / scale).coerceIn(0f, w.toFloat())
      val y1 = (det.box[1] / scale).coerceIn(0f, h.toFloat())
      val x2 = (det.box[2] / scale).coerceIn(0f, w.toFloat())
      val y2 = (det.box[3] / scale).coerceIn(0f, h.toFloat())
      if (min(x2 - x1, y2 - y1) < FaceDefaults.MIN_FACE_PX) return@mapNotNull null
      val kps = FloatArray(10)
      for (i in 0 until 10 step 2) {
        kps[i] = (det.kps[i] / scale).coerceIn(0f, w.toFloat())
        kps[i + 1] = (det.kps[i + 1] / scale).coerceIn(0f, h.toFloat())
      }
      FaceDetection(FaceBox(x1, y1, x2, y2), det.score, kps)
    }
  }

  private data class Raw(val box: FloatArray, val score: Float, val kps: FloatArray)

  private class Out(val rows: Int, val cols: Int, val buffer: FloatBuffer)

  private fun parseOutputs(result: OrtSession.Result, size: Int): List<Raw> {
    val byType = HashMap<Int, HashMap<Int, Out>>()
    for (i in 0 until result.size()) {
      val tensor = result.get(i) as? OnnxTensor ?: continue
      val shape = tensor.info.shape
      if (shape.size != 2) continue
      val rows = shape[0].toInt()
      val cols = shape[1].toInt()
      if (rows <= 0 || cols !in intArrayOf(1, 4, 10)) continue
      byType.getOrPut(cols) { HashMap() }[rows] = Out(rows, cols, tensor.floatBuffer)
    }
    val scores = byType[1].orEmpty()
    val boxes = byType[4].orEmpty()
    val kps = byType[10].orEmpty()
    val out = ArrayList<Raw>()
    for (stride in intArrayOf(8, 16, 32)) {
      val fw = size / stride
      val gh = size / stride
      val rows = fw * gh * 2
      val scoreOut = scores[rows] ?: continue
      val boxOut = boxes[rows] ?: continue
      val kpsOut = kps[rows] ?: continue
      for (i in 0 until rows) {
        val score = scoreOut.buffer.get(i)
        if (score < FaceDefaults.DET_THRESHOLD) continue
        val anchor = i / 2
        val cx = ((anchor % fw) * stride).toFloat()
        val cy = ((anchor / fw) * stride).toFloat()
        val s = stride.toFloat()
        val b = i * 4
        val box =
          floatArrayOf(
            (cx - boxOut.buffer.get(b) * s).coerceIn(0f, size.toFloat()),
            (cy - boxOut.buffer.get(b + 1) * s).coerceIn(0f, size.toFloat()),
            (cx + boxOut.buffer.get(b + 2) * s).coerceIn(0f, size.toFloat()),
            (cy + boxOut.buffer.get(b + 3) * s).coerceIn(0f, size.toFloat()),
          )
        val points = FloatArray(10)
        val k = i * 10
        for (p in 0 until 5) {
          points[2 * p] = (cx + kpsOut.buffer.get(k + 2 * p) * s).coerceIn(0f, size.toFloat())
          points[2 * p + 1] =
            (cy + kpsOut.buffer.get(k + 2 * p + 1) * s).coerceIn(0f, size.toFloat())
        }
        out.add(Raw(box, score, points))
      }
    }
    return out
  }

  private fun nms(candidates: List<Raw>): List<Raw> {
    val order = candidates.indices.sortedByDescending { candidates[it].score }.toMutableList()
    val keep = ArrayList<Raw>()
    val areas = FloatArray(candidates.size) { i ->
      val b = candidates[i].box
      max(0f, b[2] - b[0]) * max(0f, b[3] - b[1])
    }
    while (order.isNotEmpty()) {
      val bestIdx = order.removeAt(0)
      val best = candidates[bestIdx]
      keep.add(best)
      order.removeAll { idx ->
        val b = candidates[idx].box
        val x1 = max(best.box[0], b[0])
        val y1 = max(best.box[1], b[1])
        val x2 = min(best.box[2], b[2])
        val y2 = min(best.box[3], b[3])
        val inter = max(0f, x2 - x1) * max(0f, y2 - y1)
        val iou = inter / (areas[bestIdx] + areas[idx] - inter + 1e-6f)
        iou > FaceDefaults.NMS_THRESHOLD
      }
    }
    return keep
  }

  override fun close() {
    session.close()
  }
}
