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

package com.google.ai.edge.gallery.services.textrag

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

/**
 * Offline OCR for scans (images and PDF pages) with Tesseract 5 (Tesseract4Android, Russian +
 * English). The trained data lives in `assets/tessdata` and is extracted once into the app's
 * private `tesseract/tessdata` directory. A single [TessBaseAPI] instance is reused under a lock
 * (Tesseract is not thread-safe).
 */
object TextOcr {
  private const val TAG = "AGTextOcr"
  private const val ASSET_DIR = "tessdata"
  private const val LANGUAGES = "rus+eng"
  private const val MAX_IMAGE_DIM = 2200
  private const val MAX_PDF_PAGES = 40

  private val lock = Any()
  private var api: TessBaseAPI? = null
  private var initFailed = false
  private var lastError = ""

  /** True when at least one traineddata asset is bundled with the app. */
  fun isSupported(context: Context): Boolean =
    try {
      context.assets.list(ASSET_DIR)?.any { it.endsWith(".traineddata") } == true
    } catch (e: Exception) {
      false
    }

  /** Extracts bundled traineddata into `filesDir/tesseract/tessdata` once. */
  fun ensureTrainedData(context: Context): File {
    val base = File(context.filesDir, "tesseract")
    val dir = File(base, ASSET_DIR)
    if (!dir.exists()) dir.mkdirs()
    val names = runCatching { context.assets.list(ASSET_DIR)?.toList().orEmpty() }.getOrDefault(emptyList())
    for (name in names) {
      if (!name.endsWith(".traineddata")) continue
      val target = File(dir, name)
      if (target.exists() && target.length() > 0) continue
      runCatching {
        context.assets.open("$ASSET_DIR/$name").use { input ->
          target.outputStream().use { output -> input.copyTo(output) }
        }
      }
        .onFailure { Log.w(TAG, "failed to extract $name: ${it.message}") }
    }
    return base
  }

  private fun ensureApi(context: Context): TessBaseAPI? {
    api?.let {
      return it
    }
    if (initFailed) return null
    return try {
      val base = ensureTrainedData(context)
      val created = TessBaseAPI()
      val ok = created.init(base.absolutePath, LANGUAGES)
      if (!ok) {
        lastError = "Tesseract init failed (missing traineddata for $LANGUAGES)"
        created.recycle()
        initFailed = true
        return null
      }
      created.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
      runCatching { created.setVariable("user_defined_dpi", "300") }
      runCatching { created.setVariable("preserve_interword_spaces", "1") }
      api = created
      created
    } catch (t: Throwable) {
      lastError = "Tesseract unavailable: ${t.message}"
      Log.e(TAG, "Tesseract init failed", t)
      initFailed = true
      null
    }
  }

  /** Recognizes text on [bitmap]; returns null when OCR is unavailable. Empty text is "". */
  fun recognize(context: Context, bitmap: Bitmap): String? =
    synchronized(lock) {
      val engine = ensureApi(context) ?: return null
      try {
        engine.setImage(bitmap)
        engine.getUTF8Text()?.trim().orEmpty()
      } catch (t: Throwable) {
        lastError = "OCR failed: ${t.message}"
        Log.w(TAG, "OCR failed", t)
        null
      } finally {
        runCatching { engine.clear() }
      }
    }

  /** OCRs a scan image file (downscaled to [MAX_IMAGE_DIM]) and returns the text. */
  fun extractImage(context: Context, file: File): String? {
    val bitmap = decodeDownscaled(file, MAX_IMAGE_DIM) ?: return null
    return try {
      recognize(context, bitmap)
    } finally {
      bitmap.recycle()
    }
  }

  /** OCRs a MediaStore/FileProvider image URI (EXIF orientation handled by ImageDecoder). */
  fun extractUri(context: Context, uri: Uri): String? {
    val bitmap = decodeUriDownscaled(context, uri, MAX_IMAGE_DIM) ?: return null
    return try {
      recognize(context, bitmap)
    } finally {
      bitmap.recycle()
    }
  }

  /** Renders up to [maxPages] PDF pages and OCRs each of them. */
  fun extractPdf(context: Context, file: File, maxPages: Int): String? {
    val pageLimit = maxPages.coerceIn(1, MAX_PDF_PAGES)
    return try {
      ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
        PdfRenderer(pfd).use { renderer ->
          val pages = minOf(renderer.pageCount, pageLimit)
          val out = StringBuilder()
          for (i in 0 until pages) {
            val page = renderer.openPage(i)
            try {
              val scale =
                minOf(1600f / page.width.coerceAtLeast(1), 2200f / page.height.coerceAtLeast(1))
                  .coerceIn(0.5f, 6f)
              val width = (page.width * scale).toInt().coerceAtLeast(1)
              val height = (page.height * scale).toInt().coerceAtLeast(1)
              val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
              bitmap.eraseColor(Color.WHITE)
              page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
              val text =
                try {
                  recognize(context, bitmap)
                } finally {
                  bitmap.recycle()
                }
              if (text == null) return null
              if (text.isNotBlank()) {
                if (out.isNotEmpty()) out.append("\n\n")
                out.append(text)
              }
            } finally {
              runCatching { page.close() }
            }
          }
          out.toString()
        }
      }
    } catch (t: Throwable) {
      lastError = "PDF OCR failed: ${t.message}"
      Log.w(TAG, "PDF OCR failed for ${file.name}", t)
      null
    }
  }

  fun lastError(): String = lastError

  private fun decodeUriDownscaled(context: Context, uri: Uri, maxDim: Int): Bitmap? {
    return try {
      val source = ImageDecoder.createSource(context.contentResolver, uri)
      ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val w = info.size.width
        val h = info.size.height
        val largest = maxOf(w, h)
        if (largest > maxDim && largest > 0) {
          val scale = maxDim.toFloat() / largest
          decoder.setTargetSize(
            (w * scale).toInt().coerceAtLeast(1),
            (h * scale).toInt().coerceAtLeast(1),
          )
        }
      }
    } catch (t: Throwable) {
      Log.w(TAG, "image URI decode failed for $uri: ${t.message}")
      null
    }
  }

  private fun decodeDownscaled(file: File, maxDim: Int): Bitmap? {
    return try {
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeFile(file.absolutePath, bounds)
      val w = bounds.outWidth
      val h = bounds.outHeight
      if (w <= 0 || h <= 0) return null
      var sample = 1
      while (maxOf(w, h) / sample > maxDim) sample *= 2
      val opts = BitmapFactory.Options().apply { inSampleSize = sample }
      BitmapFactory.decodeFile(file.absolutePath, opts)
    } catch (t: Throwable) {
      Log.w(TAG, "image decode failed for ${file.name}: ${t.message}")
      null
    }
  }
}
