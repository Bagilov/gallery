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

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.google.ai.edge.gallery.services.rag.MediaIndexJob
import com.google.ai.edge.gallery.services.rag.MediaRagService
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi

@JsonClass(generateAdapter = true)
data class MediaIndexParams(
  val videos: Boolean = true,
  val force: Boolean = false,
  val folder: String = "",
  val date_from_ms: Long = 0L,
  val date_to_ms: Long = 0L,
)

@JsonClass(generateAdapter = true) data class MediaLibraryParams(val videos: Boolean = true)

@JsonClass(generateAdapter = true)
data class MediaSearchParams(val query: String, val top_k: Int = 5, val tag: String = "")

@JsonClass(generateAdapter = true)
data class MediaTagParams(
  val id: String,
  val tags: List<String> = emptyList(),
  val append: Boolean = false,
  /** Also add/remove from MediaStore favorites (visible in the stock gallery "Favorites"). */
  val favorite: Boolean? = null,
  /** Also copy the photo into album folder "AI Agent - <album>" visible in the stock gallery. */
  val album: String = "",
)

@JsonClass(generateAdapter = true)
data class MediaAutoTagParams(val ids: List<String> = emptyList(), val limit: Int = 5)

@JsonClass(generateAdapter = true) data class MediaListParams(val tag: String = "", val limit: Int = 20)

/**
 * Media RAG intents: index all photos/videos into the embedding index (`media_index`), semantic
 * search (`media_search`), manual tags (`media_tag`), vision auto-tagging (`media_auto_tag`) and
 * listing (`media_list`).
 */
object MediaRagIntents {
  private const val TAG = "AGMediaRagIntents"
  private val moshi = Moshi.Builder().build()

  suspend fun index(
    context: Context,
    parameters: String,
    requestPermission: suspend (String) -> Boolean,
  ): String {
    val params = parse(MediaIndexParams::class.java, parameters) ?: MediaIndexParams()
    ensureMediaPermissions(context, requestPermission, params.videos)?.let { return it }
    // No start limit: always indexes all matching unindexed media in a background job.
    return MediaIndexJob.start(
      context,
      MediaRagService.MediaFilter(
        videos = params.videos,
        force = params.force,
        folder = params.folder.trim(),
        dateFromMs = params.date_from_ms,
        dateToMs = params.date_to_ms,
      ),
    )
  }

  suspend fun library(
    context: Context,
    parameters: String,
    requestPermission: suspend (String) -> Boolean,
  ): String {
    val params = parse(MediaLibraryParams::class.java, parameters) ?: MediaLibraryParams()
    ensureMediaPermissions(context, requestPermission, params.videos)?.let { return it }
    return MediaRagService.libraryInfo(context, params.videos)
  }

  fun indexStatus(): String = MediaIndexJob.status()

  fun indexStop(context: Context): String = MediaIndexJob.stop(context)

  suspend fun search(context: Context, parameters: String): String {
    val params =
      parse(MediaSearchParams::class.java, parameters)
        ?: return "failed: invalid media_search parameters"
    return MediaRagService.search(context, params.query, params.top_k, params.tag)
  }

  fun tag(context: Context, parameters: String): String {
    val params =
      parse(MediaTagParams::class.java, parameters)
        ?: return "failed: invalid media_tag parameters"
    val parts = mutableListOf<String>()
    if (params.tags.isNotEmpty()) {
      parts.add(MediaRagService.tag(context, params.id.trim(), params.tags, params.append))
    }
    params.favorite?.let { parts.add(MediaRagService.setFavorite(context, params.id.trim(), it)) }
    if (params.album.isNotBlank()) {
      parts.add(MediaRagService.addToAlbum(context, params.id.trim(), params.album))
    }
    if (parts.isEmpty()) return "failed: nothing to do (pass tags, favorite or album)"
    return parts.joinToString("\n")
  }

  suspend fun autoTag(
    context: Context,
    parameters: String,
    requestPermission: suspend (String) -> Boolean,
  ): String {
    val params = parse(MediaAutoTagParams::class.java, parameters) ?: MediaAutoTagParams()
    ensureMediaPermissions(context, requestPermission, includeVideo = true)?.let { return it }
    return MediaRagService.autoTag(context, params.ids, params.limit)
  }

  fun list(context: Context, parameters: String): String {
    val params = parse(MediaListParams::class.java, parameters) ?: MediaListParams()
    return MediaRagService.list(context, params.tag, params.limit)
  }

  private suspend fun ensureMediaPermissions(
    context: Context,
    requestPermission: suspend (String) -> Boolean,
    includeVideo: Boolean,
  ): String? {
    val needed = mutableListOf(Manifest.permission.READ_MEDIA_IMAGES)
    if (includeVideo) needed.add(Manifest.permission.READ_MEDIA_VIDEO)
    for (permission in needed) {
      if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) continue
      val granted = requestPermission(permission)
      if (!granted) {
        return "failed: media permission $permission not granted; allow access to photos/videos"
      }
    }
    return null
  }

  private fun <T> parse(type: Class<T>, json: String): T? =
    try {
      moshi.adapter(type).fromJson(json)
    } catch (e: Exception) {
      Log.e(TAG, "failed to parse $json", e)
      null
    }
}
