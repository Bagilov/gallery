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

package com.google.ai.edge.gallery.ui.people

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import com.google.ai.edge.gallery.services.face.FaceBitmap
import com.google.ai.edge.gallery.services.face.FaceRow
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Loads square face crops from MediaStore photos with a small in-memory cache. */
object FaceCoverCache {
  private const val COVER_PX = 256
  private val semaphore = Semaphore(2)
  private val cache =
    object : LruCache<String, Bitmap>(80) {
      override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

  fun cached(faceId: String): Bitmap? = cache.get(faceId)

  suspend fun load(context: Context, face: FaceRow): Bitmap? {
    cache.get(face.id)?.let { return it }
    return semaphore.withPermit {
      cache.get(face.id)?.let { return@withPermit it }
      val bitmap =
        withContext(Dispatchers.IO) {
          val boxW = max(face.box.width, 0.02f)
          val decodeSide = (COVER_PX * 2.5f / boxW).roundToInt().coerceIn(384, 1600)
          val source = FaceBitmap.decodeScaled(context, Uri.parse(face.uri), decodeSide) ?: return@withContext null
          try {
            val w = source.width
            val h = source.height
            val pad = max(face.box.width * w, face.box.height * h) * 0.35f
            val x1 = (face.box.x1 * w - pad).roundToInt().coerceIn(0, max(0, w - 1))
            val y1 = (face.box.y1 * h - pad).roundToInt().coerceIn(0, max(0, h - 1))
            val x2 = (face.box.x2 * w + pad).roundToInt().coerceIn(x1 + 1, w)
            val y2 = (face.box.y2 * h + pad).roundToInt().coerceIn(y1 + 1, h)
            val crop = Bitmap.createBitmap(source, x1, y1, x2 - x1, y2 - y1)
            val scale = COVER_PX.toFloat() / max(crop.width, crop.height)
            val tw = (crop.width * scale).roundToInt().coerceAtLeast(1)
            val th = (crop.height * scale).roundToInt().coerceAtLeast(1)
            val cover = Bitmap.createScaledBitmap(crop, tw, th, true)
            if (cover !== crop) crop.recycle()
            if (cover === source) cover.copy(Bitmap.Config.ARGB_8888, false) else cover
          } catch (e: Exception) {
            null
          } finally {
            if (!source.isRecycled) source.recycle()
          }
        }
      if (bitmap != null) cache.put(face.id, bitmap)
      bitmap
    }
  }

  fun trim() {
    cache.trimToSize(40)
  }
}
