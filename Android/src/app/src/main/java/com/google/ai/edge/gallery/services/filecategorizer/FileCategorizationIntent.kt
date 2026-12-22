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
import com.google.ai.edge.gallery.intents.FileOperationParams
import com.google.ai.edge.gallery.intents.SharedStorage
import com.squareup.moshi.Moshi

/**
 * Implements the `organize_files` intent: a single call that starts the free on-device
 * categorization process ([FileCategorizationWorker]) for a source folder. The agent uses this to
 * hand the whole organize pass to the local model instead of issuing one move per file over the
 * paid API. Returns immediately; the worker prepares the plan and applies batch moves in the
 * background.
 */
object FileCategorizationIntent {
  private val MOSHI: Moshi = Moshi.Builder().build()

  /** Starts background categorization of [FileOperationParams.path] (default `Download`). */
  fun organize(context: Context, parameters: String): String {
    val params =
      try {
        MOSHI.adapter(FileOperationParams::class.java).fromJson(parameters.ifEmpty { "{}" })
      } catch (e: Exception) {
        null
      }
    val sourceDir =
      params?.path?.trim()?.takeIf { it.isNotEmpty() } ?: FileCategorizationWorker.DEFAULT_SOURCE_DIR
    if (!SharedStorage.isGranted()) {
      return SharedStorage.accessDeniedMessage()
    }
    FileCategorizationWorker.enqueue(context, sourceDir)
    return "succeeded: started free on-device categorization of '$sourceDir' in the background. " +
      "Files will be sorted into Archives, Installers, Documents, Media, Personal, and Other " +
      "using the local model; nothing is deleted."
  }
}