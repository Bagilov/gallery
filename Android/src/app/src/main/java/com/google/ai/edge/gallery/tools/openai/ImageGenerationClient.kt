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

package com.google.ai.edge.gallery.tools.openai

import android.util.Base64
import android.util.Log
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URL

private const val TAG = "AGImageGenerationClient"

/** Credentials and endpoint for the OpenAI-compatible images API. */
data class ImageGenConfig(
  val apiKey: String,
  val baseUrl: String = "https://api.openai.com/v1",
  val model: String = "gpt-image-1",
)

/** Image payload returned by the images API: either inline base64 or a download URL. */
sealed interface ImagePayload {
  data class InlineBase64(val value: String) : ImagePayload

  data class RemoteUrl(val value: String) : ImagePayload
}

/**
 * Minimal client for the OpenAI images API (`POST /images/generations`), backing the
 * `image_generation` tool. No image diffusion model runs on-device, so generation uses the same
 * cloud API the desktop OpenAI Agents SDK uses, with a key supplied by the user.
 */
object ImageGenerationClient {
  private const val CONNECT_TIMEOUT_MS = 15_000
  private const val READ_TIMEOUT_MS = 180_000
  private val ALLOWED_SIZES = setOf("1024x1024", "1536x1024", "1024x1536", "auto")

  /** Generates one image and returns its bytes (PNG). */
  fun generate(config: ImageGenConfig, prompt: String, size: String): ByteArray {
    val normalizedSize = if (size.trim() in ALLOWED_SIZES) size.trim() else "1024x1024"
    val body =
      JsonObject().apply {
        addProperty("model", config.model)
        addProperty("prompt", prompt)
        addProperty("size", normalizedSize)
        addProperty("n", 1)
      }
    val response =
      httpPost(
        url = config.baseUrl.trimEnd('/') + "/images/generations",
        apiKey = config.apiKey,
        jsonBody = body.toString(),
      )
    return when (val payload = parseImageResponse(response)) {
      is ImagePayload.InlineBase64 -> Base64.decode(payload.value, Base64.DEFAULT)
      is ImagePayload.RemoteUrl -> httpGetBytes(payload.value)
    }
  }

  /** Extracts the first image payload from an images API response; throws on API errors. */
  internal fun parseImageResponse(body: String): ImagePayload {
    val root = JsonParser.parseString(body).asJsonObject
    root.getAsJsonObject("error")?.let { error ->
      val message = error.get("message")?.asString ?: "image generation failed"
      throw IllegalStateException(message)
    }
    val first =
      root.getAsJsonArray("data")?.firstOrNull()?.asJsonObject
        ?: throw IllegalStateException("image generation returned no data")
    val b64 = first.get("b64_json")?.asString
    if (!b64.isNullOrEmpty()) return ImagePayload.InlineBase64(b64)
    val url = first.get("url")?.asString
    if (!url.isNullOrEmpty()) return ImagePayload.RemoteUrl(url)
    throw IllegalStateException("image generation returned neither b64_json nor url")
  }

  private fun httpPost(url: String, apiKey: String, jsonBody: String): String {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.requestMethod = "POST"
    connection.connectTimeout = CONNECT_TIMEOUT_MS
    connection.readTimeout = READ_TIMEOUT_MS
    connection.doOutput = true
    connection.setRequestProperty("Content-Type", "application/json")
    connection.setRequestProperty("Authorization", "Bearer $apiKey")
    connection.setRequestProperty("User-Agent", "EdgeGallery/1.0 (on-device image_generation)")
    try {
      connection.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
      val code = connection.responseCode
      if (code != HttpURLConnection.HTTP_OK) {
        val errorBody = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        Log.e(TAG, "images API HTTP $code: $errorBody")
        val apiMessage =
          runCatching {
              JsonParser.parseString(errorBody).asJsonObject.getAsJsonObject("error")
                ?.get("message")?.asString
            }
            .getOrNull()
        throw IllegalStateException(apiMessage ?: "images API HTTP $code")
      }
      return connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
      connection.disconnect()
    }
  }

  private fun httpGetBytes(url: String): ByteArray {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = CONNECT_TIMEOUT_MS
    connection.readTimeout = READ_TIMEOUT_MS
    try {
      val code = connection.responseCode
      if (code != HttpURLConnection.HTTP_OK) {
        throw IllegalStateException("image download HTTP $code")
      }
      return connection.inputStream.use { it.readBytes() }
    } finally {
      connection.disconnect()
    }
  }
}