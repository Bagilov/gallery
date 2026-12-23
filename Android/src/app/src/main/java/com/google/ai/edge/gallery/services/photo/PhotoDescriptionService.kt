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

package com.google.ai.edge.gallery.services.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.google.ai.edge.gallery.data.Accelerator
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelRegistry
import com.google.ai.edge.gallery.runtime.EXTRA_CONTEXT_MAX_OUTPUT_TOKENS
import com.google.ai.edge.gallery.runtime.runtimeHelper
import com.google.ai.edge.gallery.services.semanticretrieval.GemmaEmbeddingModelStore
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Photo understanding service: (1) embeds the photo with the on-device EmbeddingGemma model via
 * [GemmaEmbeddingModelStore] and (2) asks a local vision-capable Gemma model to describe what is
 * on the photo. Both models must be downloaded (EmbeddingGemma-2 for the embedding step and a
 * vision Gemma such as Gemma-4-E4B-it for the description). Runs entirely on-device through the
 * shared [runtimeHelper]; no network is required.
 */
object PhotoDescriptionService {
  private const val TAG = "AGPhotoDescription"
  const val DEFAULT_PROMPT: String =
    "Опиши, что находится на фотографии: основные объекты, люди, действия, место и обстановку. " +
      "Ответь кратко, 2–4 предложениями."
  private const val TASK_ID = "photo_description"
  private const val MAX_IMAGE_DIM = 1024
  private const val VISION_MAX_OUTPUT_TOKENS = "512"
  private const val INIT_TIMEOUT_MS = 180_000L
  private const val INFERENCE_TIMEOUT_MS = 180_000L

  /** Human-readable summary of an image embedding vector (dimension + L2 norm). */
  internal fun embeddingSummary(embedding: FloatArray?): String {
    if (embedding == null || embedding.isEmpty()) return "embedding: EmbeddingGemma failed"
    val norm = sqrt(embedding.sumOf { (it * it).toDouble() })
    return "embedding: EmbeddingGemma dim=${embedding.size}, L2 norm=" +
      String.format(java.util.Locale.US, "%.3f", norm)
  }

  /**
   * Describes the photo at [imagePath] (absolute file path or `content://` URI). Returns a
   * multi-line `succeeded ...` text or a `failed: ...` explanation.
   */
  suspend fun describe(
    context: Context,
    imagePath: String,
    prompt: String = DEFAULT_PROMPT,
  ): String {
    val resolvedPath = resolvePath(context, imagePath)
    val loaded =
      withContext(Dispatchers.IO) { loadImage(context, resolvedPath) }
        ?: return "failed: could not read image '$imagePath'"
    val parts = mutableListOf<String>()
    val (bytes, bitmap) = loaded

    // 1. EmbeddingGemma image embedding (skipped when the model is not downloaded).
    val embedModel = ModelRegistry.findFirst { it.name.contains("EmbeddingGemma", ignoreCase = true) }
    if (embedModel == null || !isInstalled(context, embedModel)) {
      parts.add("embedding: skipped (EmbeddingGemma model is not downloaded)")
    } else {
      val embedding =
        withContext(Dispatchers.IO) {
          runCatching {
              val embedder =
                GemmaEmbeddingModelStore.getOrCreateEmbedder(
                  modelPath = embedModel.getPath(context),
                  // CPU is stable for MediaPipe UniversalEmbedder on this device (GPU init crashed
                  // the process in testing); the 740M image embedder is fast enough on CPU.
                  accelerator = Accelerator.CPU,
                  context = context,
                  visionAccelerator = Accelerator.CPU,
                  audioAccelerator = embedModel.backendSpec.audioAccelerator,
                )
              embedder.generateImageEmbedding(bytes)
            }
            .onFailure { Log.w(TAG, "image embedding failed", it) }
            .getOrNull()
        }
      parts.add(embeddingSummary(embedding))
    }

    // 2. Description with a local vision-capable Gemma model (single engine: the model instance is
    // reused when the agent already runs it locally, so memory is not doubled).
    val visionBase = findVisionModel(context)
    if (visionBase == null) {
      parts.add("failed: no downloaded vision-capable local model (e.g. Gemma-4-E4B-it)")
      return "failed\n" + parts.joinToString("\n")
    }
    val description = describeWithModel(context, visionBase, bitmap, prompt)
    if (description.isNullOrBlank()) {
      parts.add("failed: local vision model '${visionBase.name}' returned no description")
      return "failed\n" + parts.joinToString("\n")
    }
    parts.add("model: ${visionBase.name}")
    parts.add("description: $description")
    return "succeeded\n" + parts.joinToString("\n")
  }

  /** Resolves a relative path against the agent sandbox (`agent_files`); absolute/URI stay as is. */
  private fun resolvePath(context: Context, path: String): String {
    if (path.startsWith("content://") || File(path).isAbsolute) return path
    val root = File(context.getExternalFilesDir(null), "agent_files")
    return File(root, path).path
  }

  /**
   * Runs a local vision-model prompt over [bitmap] and returns the raw reply (used by the media
   * RAG tagger). Returns null when no vision model is available or inference fails.
   */
  suspend fun caption(context: Context, bitmap: Bitmap, prompt: String): String? {
    val model = findVisionModel(context) ?: return null
    return describeWithModel(context, model, bitmap, prompt)
  }

  private fun isInstalled(context: Context, model: Model): Boolean =
    runCatching { File(model.getPath(context)).exists() }.getOrDefault(false)

  private fun findVisionModel(context: Context): Model? {
    val preferred = listOf("Gemma-4-E4B-it", "Gemma-4-E2B-it", "Gemma-3n-E4B-it", "Gemma-3n-E2B-it")
    for (name in preferred) {
      ModelRegistry.find(name)?.let { if (isInstalled(context, it)) return it }
    }
    return ModelRegistry.all().firstOrNull { model ->
      !model.name.contains("EmbeddingGemma", ignoreCase = true) &&
        (model.name.startsWith("Gemma-4") || model.name.startsWith("Gemma-3")) &&
        isInstalled(context, model)
    }
  }

  private fun loadImage(context: Context, path: String): Pair<ByteArray, Bitmap>? {
    val bytes =
      try {
        if (path.startsWith("content://")) {
          context.contentResolver.openInputStream(Uri.parse(path))?.use { it.readBytes() }
        } else {
          val file = File(path)
          if (file.exists()) file.readBytes() else null
        }
      } catch (e: Exception) {
        Log.w(TAG, "read image failed: ${e.message}")
        null
      } ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_IMAGE_DIM) sample *= 2
    val bitmap =
      BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample },
      ) ?: return null
    return bytes to bitmap
  }

  private suspend fun describeWithModel(
    context: Context,
    model: Model,
    bitmap: Bitmap,
    prompt: String,
  ): String? {
    if (model.instance == null) {
      val initialized =
        withTimeoutOrNull(INIT_TIMEOUT_MS) {
          suspendCancellableCoroutine<Boolean> { continuation ->
            model.runtimeHelper.initialize(
              context = context,
              model = model,
              taskId = TASK_ID,
              supportImage = true,
              supportAudio = false,
              onDone = { error ->
                if (continuation.isActive) continuation.resume(error.isEmpty())
              },
            )
          }
        } ?: false
      if (!initialized || model.instance == null) return null
    }
    model.runtimeHelper.resetConversation(model, supportImage = true, supportAudio = false)
    return withTimeoutOrNull(INFERENCE_TIMEOUT_MS) {
      suspendCancellableCoroutine<String?> { continuation ->
        val reply = StringBuilder()
        model.runtimeHelper.runInference(
          model = model,
          input = prompt,
          resultListener = { partial, done, _ ->
            reply.append(partial)
            if (done && continuation.isActive) continuation.resume(reply.toString().trim())
          },
          cleanUpListener = {
            if (continuation.isActive) continuation.resume(reply.toString().trim())
          },
          onError = { message ->
            Log.w(TAG, "vision inference failed: $message")
            if (continuation.isActive) continuation.resume(null)
          },
          images = listOf(bitmap),
          extraContext = mapOf(EXTRA_CONTEXT_MAX_OUTPUT_TOKENS to VISION_MAX_OUTPUT_TOKENS),
        )
        continuation.invokeOnCancellation { model.runtimeHelper.stopResponse(model) }
      }
    }
  }
}
