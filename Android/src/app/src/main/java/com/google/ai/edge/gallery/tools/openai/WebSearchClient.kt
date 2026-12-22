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

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val TAG = "AGWebSearchClient"

/** A single web search result. */
data class WebSearchResult(val title: String, val url: String, val snippet: String)

/**
 * Keyless web search used by the `web_search` tool.
 *
 * It first asks the DuckDuckGo Instant Answer API (which needs no API key) and falls back to the
 * Wikipedia search API when the instant answer has no usable results, so a query with a factual or
 * encyclopedic intent still returns something useful while running fully on-device.
 */
object WebSearchClient {
  private const val DUCKDUCKGO_ENDPOINT = "https://api.duckduckgo.com/"
  private const val WIKIPEDIA_ENDPOINT = "https://en.wikipedia.org/w/api.php"
  private const val CONNECT_TIMEOUT_MS = 10_000
  private const val READ_TIMEOUT_MS = 15_000
  private val HTML_TAG = Regex("<[^>]+>")

  /** Runs [query] and returns up to [maxResults] results. */
  fun search(query: String, maxResults: Int): List<WebSearchResult> {
    val limit = maxResults.coerceIn(1, 10)
    val duckDuckGo = runCatching { searchDuckDuckGo(query, limit) }.getOrElse {
      Log.w(TAG, "DuckDuckGo search failed for '$query'", it)
      emptyList()
    }
    if (duckDuckGo.isNotEmpty()) {
      return duckDuckGo
    }
    return runCatching { searchWikipedia(query, limit) }.getOrElse {
      Log.w(TAG, "Wikipedia search failed for '$query'", it)
      emptyList()
    }
  }

  /** Serialized results larger than this are capped so one search cannot fill the model context. */
  const val MAX_RESULT_CHARS: Int = 6_000

  /**
   * Caps [json] to [maxChars]. When the cut lands between result objects the prefix is closed as a
   * valid JSON array; otherwise the raw prefix is returned so the model still sees the lead text.
   */
  internal fun capResultJson(json: String, maxChars: Int = MAX_RESULT_CHARS): String {
    if (json.length <= maxChars) return json
    val cut = json.lastIndexOf("},", maxChars)
    return if (cut > 0) json.substring(0, cut + 1) + "]" else json.take(maxChars)
  }

  /** Serializes [results] to a JSON string for the model. */
  fun toJson(results: List<WebSearchResult>): String {
    val array = com.google.gson.JsonArray()
    for (result in results) {
      val obj = JsonObject()
      obj.addProperty("title", result.title)
      obj.addProperty("url", result.url)
      obj.addProperty("snippet", result.snippet)
      array.add(obj)
    }
    return Gson().toJson(array)
  }

  private fun searchDuckDuckGo(query: String, limit: Int): List<WebSearchResult> {
    val encoded = URLEncoder.encode(query, "UTF-8")
    val body = httpGet("$DUCKDUCKGO_ENDPOINT?q=$encoded&format=json&no_html=1&skip_disambig=1")
    return parseDuckDuckGo(body, query, limit)
  }

  /** Parses a DuckDuckGo Instant Answer API response; exposed for unit tests. */
  internal fun parseDuckDuckGo(body: String, query: String, limit: Int): List<WebSearchResult> {
    val root = JsonParser.parseString(body).asJsonObject
    val results = mutableListOf<WebSearchResult>()
    val heading = root.get("Heading")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
    val abstractText =
      root.get("AbstractText")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
    val abstractUrl = root.get("AbstractURL")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
    if (abstractText.isNotBlank()) {
      results.add(WebSearchResult(heading.ifBlank { query }, abstractUrl, abstractText))
    }
    root.getAsJsonArray("RelatedTopics")?.forEach { element ->
      if (results.size >= limit) return@forEach
      if (!element.isJsonObject) return@forEach
      val topic = element.asJsonObject
      val text = topic.get("Text")?.takeIf { it.isJsonPrimitive }?.asString
      val firstUrl = topic.get("FirstURL")?.takeIf { it.isJsonPrimitive }?.asString
      if (text != null && firstUrl != null) {
        results.add(WebSearchResult(text.substringBefore(" - "), firstUrl, text))
      }
    }
    return results.take(limit)
  }

  private fun searchWikipedia(query: String, limit: Int): List<WebSearchResult> {
    val encoded = URLEncoder.encode(query, "UTF-8")
    val body =
      httpGet(
        "$WIKIPEDIA_ENDPOINT?action=query&list=search&format=json&srlimit=$limit&srsearch=$encoded"
      )
    return parseWikipedia(body, limit)
  }

  /** Parses a Wikipedia search API response; exposed for unit tests. */
  internal fun parseWikipedia(body: String, limit: Int): List<WebSearchResult> {
    val root = JsonParser.parseString(body).asJsonObject
    val search = root.getAsJsonObject("query")?.getAsJsonArray("search") ?: return emptyList()
    return search.mapNotNull { element ->
        val obj = element.asJsonObject
        val title = obj.get("title")?.asString ?: return@mapNotNull null
        val snippet = obj.get("snippet")?.asString?.replace(HTML_TAG, "").orEmpty()
        WebSearchResult(
          title = title,
          url = "https://en.wikipedia.org/wiki/" + URLEncoder.encode(title.replace(' ', '_'), "UTF-8"),
          snippet = snippet,
        )
      }
      .take(limit)
  }

  private fun httpGet(url: String): String {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.requestMethod = "GET"
    connection.connectTimeout = CONNECT_TIMEOUT_MS
    connection.readTimeout = READ_TIMEOUT_MS
    connection.setRequestProperty("User-Agent", "EdgeGallery/1.0 (on-device web_search)")
    try {
      val code = connection.responseCode
      if (code != HttpURLConnection.HTTP_OK) {
        throw IllegalStateException("HTTP $code for $url")
      }
      return connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
      connection.disconnect()
    }
  }
}