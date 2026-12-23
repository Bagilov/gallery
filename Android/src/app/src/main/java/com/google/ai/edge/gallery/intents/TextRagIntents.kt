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
import com.google.ai.edge.gallery.services.textrag.TextIndexJob
import com.google.ai.edge.gallery.services.textrag.TextRagService
import com.google.ai.edge.gallery.services.textrag.TextRagSources
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi

@JsonClass(generateAdapter = true)
data class TextIndexParams(
  val force: Boolean = false,
  val folder: String = "",
  val scans: Boolean = true,
  val text: Boolean = true,
  val date_from_ms: Long = 0L,
  val date_to_ms: Long = 0L,
  val max_pages: Int = 4,
)

@JsonClass(generateAdapter = true)
data class TextSearchParams(
  val query: String,
  val top_k: Int = 5,
  val tag: String = "",
  val kind: String = "",
)

@JsonClass(generateAdapter = true) data class TextListParams(
  val tag: String = "",
  val kind: String = "",
  val limit: Int = 20,
)

@JsonClass(generateAdapter = true)
data class TextTagParams(
  val id: String,
  val tags: List<String> = emptyList(),
  val append: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class TextGetParams(val id: String, val max_chars: Int = 6000)

@JsonClass(generateAdapter = true)
data class TextNoteParams(
  val id: String = "",
  val title: String = "",
  val text: String = "",
  val tags: List<String> = emptyList(),
  val delete: Boolean = false,
)

/**
 * Text RAG intents: index text files, notes and OCR-recognized scans (`text_index`), semantic
 * search (`text_search`), note authoring (`text_note`), tags (`text_tag`), listing (`text_list`)
 * and full-text retrieval (`text_get`).
 */
object TextRagIntents {
  private const val TAG = "AGTextRagIntents"
  private val moshi = Moshi.Builder().build()

  suspend fun library(context: Context, parameters: String): String =
    TextRagService.libraryInfo(context)

  suspend fun index(context: Context, parameters: String): String {
    val params = parse(TextIndexParams::class.java, parameters) ?: TextIndexParams()
    return TextIndexJob.start(
      context,
      TextRagSources.Filter(
        force = params.force,
        folder = params.folder.trim(),
        scans = params.scans,
        text = params.text,
        dateFromMs = params.date_from_ms,
        dateToMs = params.date_to_ms,
        maxPages = params.max_pages,
      ),
    )
  }

  fun indexStatus(): String = TextIndexJob.status()

  fun indexStop(context: Context): String = TextIndexJob.stop(context)

  suspend fun search(context: Context, parameters: String): String {
    val params =
      parse(TextSearchParams::class.java, parameters)
        ?: return "failed: invalid text_search parameters (query is required)"
    return TextRagService.search(
      context,
      params.query,
      params.top_k,
      params.tag.trim(),
      params.kind.trim(),
    )
  }

  suspend fun note(context: Context, parameters: String): String {
    val params =
      parse(TextNoteParams::class.java, parameters)
        ?: return "failed: invalid text_note parameters"
    return TextRagService.saveNote(
      context,
      params.id,
      params.title,
      params.text,
      params.tags,
      params.delete,
    )
  }

  fun tag(context: Context, parameters: String): String {
    val params =
      parse(TextTagParams::class.java, parameters)
        ?: return "failed: invalid text_tag parameters"
    return TextRagService.tag(context, params.id, params.tags, params.append)
  }

  fun list(context: Context, parameters: String): String {
    val params = parse(TextListParams::class.java, parameters) ?: TextListParams()
    return TextRagService.list(context, params.tag.trim(), params.kind.trim(), params.limit)
  }

  fun get(context: Context, parameters: String): String {
    val params =
      parse(TextGetParams::class.java, parameters)
        ?: return "failed: invalid text_get parameters (id is required)"
    return TextRagService.get(context, params.id, params.max_chars)
  }

  private fun <T> parse(type: Class<T>, json: String): T? =
    try {
      moshi.adapter(type).fromJson(json.ifBlank { "{}" })
    } catch (e: Exception) {
      Log.e(TAG, "failed to parse $json", e)
      null
    }
}
