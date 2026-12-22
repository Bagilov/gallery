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

package com.google.ai.edge.gallery.agent.api

import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Result of a lightweight probe of an OpenAI-compatible endpoint. */
sealed interface ApiConnectionResult {
  /** The endpoint answered 2xx; [modelIds] are the ids listed by `GET /models`. */
  data class Ok(val modelIds: List<String>) : ApiConnectionResult

  /** The endpoint was unreachable or returned a non-2xx status. */
  data class Failed(val message: String) : ApiConnectionResult
}

/**
 * Lightweight probe used by the API models panel: sends `GET {baseUrl}/models` with the provided
 * key and reports whether the endpoint is reachable and which models it lists.
 */
object ApiConnectionCheck {
  private const val CONNECT_TIMEOUT_MS = 10_000
  private const val READ_TIMEOUT_MS = 15_000
  private const val MAX_ERROR_BODY_CHARS = 200

  /**
   * Probes [baseUrl] with [apiKey]. Never throws: network and HTTP errors come back as
   * [ApiConnectionResult.Failed].
   */
  suspend fun check(baseUrl: String, apiKey: String): ApiConnectionResult =
    withContext(Dispatchers.IO) {
      var connection: HttpURLConnection? = null
      try {
        val url = URL(baseUrl.trim().trimEnd('/') + "/models")
        connection =
          (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            if (apiKey.isNotBlank()) setRequestProperty("Authorization", "Bearer $apiKey")
          }
        val code = connection.responseCode
        if (code !in 200..299) {
          val body = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
          val suffix = if (body.isBlank()) "" else ": ${body.take(MAX_ERROR_BODY_CHARS)}"
          return@withContext ApiConnectionResult.Failed("HTTP $code$suffix")
        }
        val text = connection.inputStream.bufferedReader().use { it.readText() }
        ApiConnectionResult.Ok(parseModelIds(text))
      } catch (e: Exception) {
        ApiConnectionResult.Failed(e.message ?: e.javaClass.simpleName)
      } finally {
        connection?.disconnect()
      }
    }

  /** Extracts `data[].id` from an OpenAI-style `/models` payload; never throws. */
  internal fun parseModelIds(json: String): List<String> =
    runCatching {
        JsonParser.parseString(json)
          .asJsonObject
          .getAsJsonArray("data")
          ?.mapNotNull { element ->
            element
              .asJsonObject
              .get("id")
              ?.takeIf { id -> id.isJsonPrimitive && id.asJsonPrimitive.isString }
              ?.asString
          }
          ?: emptyList()
      }
      .getOrDefault(emptyList())
}
