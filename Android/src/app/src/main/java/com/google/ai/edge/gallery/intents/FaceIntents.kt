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
import com.google.ai.edge.gallery.services.face.FaceFilter
import com.google.ai.edge.gallery.services.face.FaceIndexJob
import com.google.ai.edge.gallery.services.face.FaceService
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi

@JsonClass(generateAdapter = true)
data class FaceIndexParams(
  val force: Boolean = false,
  val folder: String = "",
  val date_from_ms: Long = 0L,
  val date_to_ms: Long = 0L,
)

@JsonClass(generateAdapter = true) data class FaceCollectionsParams(val include_hidden: Boolean = false)

@JsonClass(generateAdapter = true)
data class FaceCollectionParams(val id: Long = 0L, val limit: Int = 200)

@JsonClass(generateAdapter = true) data class FaceRenameParams(val id: Long = 0L, val name: String = "")

@JsonClass(generateAdapter = true)
data class FaceMergeParams(val source: Long = 0L, val target: Long = 0L)

@JsonClass(generateAdapter = true)
data class FaceHideParams(val id: Long = 0L, val hidden: Boolean = true)

@JsonClass(generateAdapter = true)
data class FaceMoveParams(val faces: List<String> = emptyList(), val target: Long = 0L)

/**
 * On-device people intents: background face indexing (`face_index`) with status/stop, listing
 * people (`face_collections`, `face_collection`), user-assigned names/merge/hide and moving faces
 * between people (`face_move`).
 */
object FaceIntents {
  private const val TAG = "AGFaceIntents"
  private val moshi = Moshi.Builder().build()

  suspend fun index(
    context: Context,
    parameters: String,
    requestPermission: suspend (String) -> Boolean,
  ): String {
    val params = parse(FaceIndexParams::class.java, parameters) ?: FaceIndexParams()
    if (context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) !=
        PackageManager.PERMISSION_GRANTED
    ) {
      val granted = requestPermission(Manifest.permission.READ_MEDIA_IMAGES)
      if (!granted) {
        return "failed: media permission ${Manifest.permission.READ_MEDIA_IMAGES} not granted; " +
          "allow access to photos"
      }
    }
    return FaceIndexJob.start(
      context,
      FaceFilter(
        force = params.force,
        folder = params.folder.trim(),
        dateFromMs = params.date_from_ms,
        dateToMs = params.date_to_ms,
      ),
    )
  }

  fun indexStatus(): String = FaceIndexJob.status()

  fun indexStop(context: Context): String = FaceIndexJob.stop(context)

  fun collections(context: Context, parameters: String): String {
    val params = parse(FaceCollectionsParams::class.java, parameters) ?: FaceCollectionsParams()
    return FaceService.collections(context, params.include_hidden)
  }

  fun collection(context: Context, parameters: String): String {
    val params =
      parse(FaceCollectionParams::class.java, parameters)
        ?: return "failed: invalid face_collection parameters"
    return FaceService.collection(context, params.id, params.limit)
  }

  fun rename(context: Context, parameters: String): String {
    val params =
      parse(FaceRenameParams::class.java, parameters)
        ?: return "failed: invalid face_rename parameters"
    return FaceService.rename(context, params.id, params.name)
  }

  fun merge(context: Context, parameters: String): String {
    val params =
      parse(FaceMergeParams::class.java, parameters)
        ?: return "failed: invalid face_merge parameters"
    return FaceService.merge(context, params.source, params.target)
  }

  fun hide(context: Context, parameters: String): String {
    val params =
      parse(FaceHideParams::class.java, parameters)
        ?: return "failed: invalid face_hide parameters"
    return FaceService.hide(context, params.id, params.hidden)
  }

  fun move(context: Context, parameters: String): String {
    val params =
      parse(FaceMoveParams::class.java, parameters)
        ?: return "failed: invalid face_move parameters"
    return FaceService.move(context, params.faces, params.target)
  }

  private fun <T> parse(type: Class<T>, json: String): T? =
    try {
      moshi.adapter(type).fromJson(json)
    } catch (e: Exception) {
      Log.e(TAG, "failed to parse $json", e)
      null
    }
}
