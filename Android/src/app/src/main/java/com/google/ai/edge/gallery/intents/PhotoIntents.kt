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

package com.google.ai.edge.gallery.intents

import android.content.Context
import android.util.Log
import com.google.ai.edge.gallery.services.photo.PhotoDescriptionService
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi

@JsonClass(generateAdapter = true)
data class DescribePhotoParams(val path: String, val prompt: String = "")

/** `describe_photo` intent: EmbeddingGemma image embedding + local Gemma vision description. */
object PhotoIntents {
  private const val TAG = "AGPhotoIntents"
  private val moshi = Moshi.Builder().build()

  suspend fun describePhoto(context: Context, parameters: String): String {
    val params =
      parse(DescribePhotoParams::class.java, parameters)
        ?: return "failed: invalid describe_photo parameters"
    val path = params.path.trim()
    if (path.isEmpty()) return "failed: path is required"
    val prompt = params.prompt.trim().ifEmpty { PhotoDescriptionService.DEFAULT_PROMPT }
    return PhotoDescriptionService.describe(context, path, prompt)
  }

  private fun <T> parse(type: Class<T>, json: String): T? =
    try {
      moshi.adapter(type).fromJson(json)
    } catch (e: Exception) {
      Log.e(TAG, "failed to parse $json", e)
      null
    }
}
