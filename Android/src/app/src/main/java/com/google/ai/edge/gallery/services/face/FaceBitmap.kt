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

package com.google.ai.edge.gallery.services.face

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import kotlin.math.max
import kotlin.math.roundToInt

/** Bitmap decoding (EXIF-aware, software) and RGB NCHW conversion for ONNX inputs. */
object FaceBitmap {
  private const val TAG = "AGFaceBitmap"

  /** Decodes [uri] with EXIF rotation applied, keeping the longest side at most [maxSide]. */
  fun decodeScaled(context: Context, uri: Uri, maxSide: Int): Bitmap? =
    try {
      val source = ImageDecoder.createSource(context.contentResolver, uri)
      ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val longest = max(info.size.width, info.size.height)
        if (longest > maxSide && longest > 0) {
          val scale = maxSide.toFloat() / longest
          decoder.setTargetSize(
            (info.size.width * scale).roundToInt().coerceAtLeast(1),
            (info.size.height * scale).roundToInt().coerceAtLeast(1),
          )
        }
      }
    } catch (e: Exception) {
      Log.w(TAG, "decode failed for $uri: ${e.message}")
      null
    }

  /** Converts pixels to RGB CHW floats normalized as (pixel - mean) / scale. */
  fun rgbNchw(bitmap: Bitmap, mean: Float, scale: Float): FloatArray {
    val w = bitmap.width
    val h = bitmap.height
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val plane = w * h
    val out = FloatArray(plane * 3)
    for (i in pixels.indices) {
      val p = pixels[i]
      out[i] = (((p shr 16) and 0xFF) - mean) / scale
      out[plane + i] = (((p shr 8) and 0xFF) - mean) / scale
      out[2 * plane + i] = ((p and 0xFF) - mean) / scale
    }
    return out
  }
}
