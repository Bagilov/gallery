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

package com.google.ai.edge.gallery.services.filecategorizer

import android.content.Context
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.runtime.EXTRA_CONTEXT_MAX_OUTPUT_TOKENS
import com.google.ai.edge.gallery.runtime.runtimeHelper
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout

/**
 * [FileClassifier] backed by a local on-device model (Gemma) through the shared [runtimeHelper], so
 * categorization runs for free with no network. Each [complete] call resets the conversation and
 * runs one inference pass, collecting the streamed reply into a single string. The model is loaded
 * lazily on first use and must be freed with [release] when categorization finishes.
 */
class LocalGemmaFileClassifier(
  private val context: Context,
  private val model: Model,
  private val taskId: String = TASK_ID,
) : FileClassifier {
  override suspend fun complete(prompt: String): String {
    ensureInitialized()
    model.runtimeHelper.resetConversation(model, supportImage = false, supportAudio = false)
    return withTimeout(INFERENCE_TIMEOUT_MS) {
      suspendCancellableCoroutine { continuation ->
        val reply = StringBuilder()
        model.runtimeHelper.runInference(
          model = model,
          input = prompt,
          resultListener = { partial, done, _ ->
            reply.append(partial)
            if (done && continuation.isActive) {
              continuation.resumeWith(Result.success(reply.toString()))
            }
          },
          cleanUpListener = {
            if (continuation.isActive) continuation.resumeWith(Result.success(reply.toString()))
          },
          onError = { message ->
            if (continuation.isActive) {
              continuation.resumeWith(Result.failure(IllegalStateException(message)))
            }
          },
          extraContext = mapOf(EXTRA_CONTEXT_MAX_OUTPUT_TOKENS to MAX_OUTPUT_TOKENS),
        )
        continuation.invokeOnCancellation { model.runtimeHelper.stopResponse(model) }
      }
    }
  }

  private suspend fun ensureInitialized() {
    if (model.instance != null) return
    withTimeout(INIT_TIMEOUT_MS) {
      suspendCancellableCoroutine<Unit> { continuation ->
        model.runtimeHelper.initialize(
          context = context,
          model = model,
          taskId = taskId,
          supportImage = false,
          supportAudio = false,
          onDone = { error ->
            if (model.instance != null) {
              continuation.resumeWith(Result.success(Unit))
            } else {
              continuation.resumeWith(
                Result.failure(IllegalStateException(error.ifEmpty { "model initialization failed" }))
              )
            }
          },
        )
      }
    }
  }

  /** Frees the model's engine and conversation. Safe to call even if never initialized. */
  fun release() {
    model.runtimeHelper.cleanUp(model) {}
  }

  companion object {
    const val TASK_ID = "file_categorizer"
    private const val MAX_OUTPUT_TOKENS = "2048"
    private const val INIT_TIMEOUT_MS = 180_000L
    private const val INFERENCE_TIMEOUT_MS = 180_000L
  }
}