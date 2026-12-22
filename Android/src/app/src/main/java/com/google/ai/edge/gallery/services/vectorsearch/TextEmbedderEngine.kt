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
import android.util.Log
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.text.textembedder.TextEmbedder
import com.google.mediapipe.tasks.text.textembedder.TextEmbedder.TextEmbedderOptions

/**
 * Single-instance wrapper around MediaPipe's [TextEmbedder] running the bundled Universal Sentence
 * Encoder model. Inference is synchronous and guarded by a lock because a [TextEmbedder] is not
 * thread-safe; parallelism is achieved by running several engines in [MultithreadedEmbedder].
 */
class TextEmbedderEngine(
  context: Context,
  private val modelAssetPath: String = MODEL_ASSET_PATH,
) : AutoCloseable {
  private val appContext: Context = context.applicationContext
  private val lock = Any()
  private var embedder: TextEmbedder? = null
  private var initFailed = false

  @Volatile private var closed = false

  /** Returns the embedding for [text], or null when the model is unavailable or inference fails. */
  fun embed(text: String): FloatArray? {
    if (closed || text.isBlank()) return null
    synchronized(lock) {
      if (closed || initFailed) return null
      val engine = ensureInitialized() ?: return null
      return try {
        engine.embed(text).embeddingResult().embeddings().firstOrNull()?.floatEmbedding()
      } catch (t: Throwable) {
        Log.w(TAG, "Text embedding inference failed", t)
        null
      }
    }
  }

  private fun ensureInitialized(): TextEmbedder? {
    embedder?.let {
      return it
    }
    return try {
      val options =
        TextEmbedderOptions.builder()
          .setBaseOptions(BaseOptions.builder().setModelAssetPath(modelAssetPath).build())
          .build()
      TextEmbedder.createFromOptions(appContext, options).also { embedder = it }
    } catch (t: Throwable) {
      Log.e(TAG, "Failed to initialize TextEmbedder from $modelAssetPath", t)
      initFailed = true
      null
    }
  }

  override fun close() {
    synchronized(lock) {
      closed = true
      try {
        embedder?.close()
      } catch (t: Throwable) {
        Log.w(TAG, "Error closing TextEmbedder", t)
      }
      embedder = null
    }
  }

  companion object {
    const val MODEL_ASSET_PATH = "models/universal_sentence_encoder.tflite"
    private const val TAG = "AGTextEmbedderEngine"
  }
}
