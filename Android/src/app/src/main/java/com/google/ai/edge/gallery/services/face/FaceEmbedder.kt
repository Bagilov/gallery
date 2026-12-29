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

/** ArcFace MobileFaceNet embedder (w600k_mbf from buffalo_sc), 512-d L2-normalized output. */
class FaceEmbedder(modelBytes: ByteArray) : AutoCloseable {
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

  /** Embeds an aligned 112x112 face crop into a 512-d unit vector. */
  fun embed(crop: Bitmap): FloatArray {
    val data = FaceBitmap.rgbNchw(crop, 127.5f, 127.5f)
    return OnnxTensor.createTensor(
        env,
        FloatBuffer.wrap(data),
        longArrayOf(1, 3, FaceAligner.SIZE.toLong(), FaceAligner.SIZE.toLong()),
      )
      .use { input ->
        session.run(mapOf(inputName to input)).use { result ->
          val tensor = result.get(0) as OnnxTensor
          val buffer = tensor.floatBuffer
          val dim = buffer.remaining().coerceAtMost(FaceDefaults.EMBEDDING_DIM)
          val values = FloatArray(dim)
          for (i in 0 until dim) values[i] = buffer.get(buffer.position() + i)
          FaceClusterer.normalize(values)
        }
      }
  }

  override fun close() {
    session.close()
  }
}
