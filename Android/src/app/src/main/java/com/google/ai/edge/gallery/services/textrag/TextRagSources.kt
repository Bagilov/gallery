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
import android.util.Log
import com.google.ai.edge.gallery.intents.FileSystemHandler
import com.google.ai.edge.gallery.intents.SharedStorage
import java.io.File

/**
 * Discovers indexable sources for the text RAG: the agent sandbox (`agent_files`) always, and
 * shared `Documents` + `Download` when "All files access" is granted. Text files (txt/md/code/
 * docx) are read directly; scans (PDF and images) are recognized with offline Tesseract OCR.
 */
object TextRagSources {
  private const val TAG = "AGTextRagSources"

  const val SOURCE_SANDBOX = "sandbox"
  const val SOURCE_DOCUMENTS = "documents"
  const val SOURCE_DOWNLOAD = "download"

  const val MAX_TEXT_BYTES = 2_000_000L
  const val MAX_PDF_BYTES = 80_000_000L
  const val MAX_IMAGE_BYTES = 30_000_000L
  const val MAX_STORED_TEXT_CHARS = 200_000

  data class Root(val label: String, val dir: File)

  data class SourceFile(
    val file: File,
    val source: String,
    val kind: String,
    val title: String,
    val uri: String,
    val docId: String,
    val dateMs: Long,
    val sizeBytes: Long,
  )

  data class Filter(
    val force: Boolean = false,
    val folder: String = "",
    val scans: Boolean = true,
    val text: Boolean = true,
    val dateFromMs: Long = 0L,
    val dateToMs: Long = 0L,
    val maxPages: Int = 4,
  )

  fun roots(context: Context): List<Root> {
    val out = ArrayList<Root>()
    out.add(Root(SOURCE_SANDBOX, FileSystemHandler.rootDir(context)))
    if (SharedStorage.isGranted()) {
      val external = SharedStorage.root()
      val documents = File(external, "Documents")
      if (documents.isDirectory) out.add(Root(SOURCE_DOCUMENTS, documents))
      val download = File(external, "Download")
      if (download.isDirectory) out.add(Root(SOURCE_DOWNLOAD, download))
    }
    return out
  }

  /** Scans all sources (without OCR) and returns the files matching [filter]. */
  fun scan(context: Context, filter: Filter): List<SourceFile> {
    val out = ArrayList<SourceFile>()
    val seenIds = HashSet<String>()
    for (root in roots(context)) {
      if (!root.dir.isDirectory) continue
      root.dir
        .walkTopDown()
        .onEnter { dir ->
          dir == root.dir ||
            (!dir.name.startsWith(".") && dir.name != "node_modules" && dir.name != "Android")
        }
        .filter { it.isFile && !it.name.startsWith(".") }
        .forEach { file ->
          val rel = file.relativeTo(root.dir).path
          if (filter.folder.isNotBlank() &&
            !rel.contains(filter.folder, ignoreCase = true) &&
            !root.label.contains(filter.folder, ignoreCase = true)
          ) {
            return@forEach
          }
          val date = file.lastModified()
          if (filter.dateFromMs > 0 && date < filter.dateFromMs) return@forEach
          if (filter.dateToMs > 0 && date > filter.dateToMs) return@forEach
          val name = file.name
          val kind =
            when {
              TextRagFiles.isTextFile(name) -> TextRagFiles.KIND_TEXT
              filter.scans && TextRagFiles.isScanFile(name) -> TextRagFiles.KIND_SCAN
              else -> return@forEach
            }
          if (kind == TextRagFiles.KIND_TEXT && !filter.text) return@forEach
          if (!withinBudget(file, kind)) return@forEach
          val prefix = if (kind == TextRagFiles.KIND_SCAN) "scan" else "file"
          val id = TextRagFiles.docId(prefix, file.absolutePath)
          if (!seenIds.add(id)) return@forEach
          out.add(
            SourceFile(
              file = file,
              source = root.label,
              kind = kind,
              title = name,
              uri = file.absolutePath,
              docId = id,
              dateMs = date,
              sizeBytes = file.length(),
            )
          )
        }
    }
    return out.sortedWith(compareBy({ it.source }, { it.uri }))
  }

  private fun withinBudget(file: File, kind: String): Boolean {
    val size = file.length()
    return when {
      kind == TextRagFiles.KIND_SCAN && TextRagFiles.isPdfFile(file.name) ->
        size in 1..MAX_PDF_BYTES
      kind == TextRagFiles.KIND_SCAN -> size in 1..MAX_IMAGE_BYTES
      else -> size in 1..MAX_TEXT_BYTES
    }
  }

  /**
   * Extracts the text of [file] (plain/UX text, DOCX or OCR for scans). Returns null when the file
   * cannot be read or OCR is unavailable; blank results mean "no text found".
   */
  fun readText(context: Context, file: File, kind: String, maxPages: Int): String? {
    return try {
      val name = file.name.lowercase()
      when {
        name.endsWith(".docx") ->
          file.inputStream().use { TextRagFiles.extractDocxText(it) }
        kind == TextRagFiles.KIND_SCAN && TextRagFiles.isPdfFile(name) ->
          TextOcr.extractPdf(context, file, maxPages)
        kind == TextRagFiles.KIND_SCAN -> TextOcr.extractImage(context, file)
        else -> readBoundedText(file)
      }
        ?.trim()
        ?.take(MAX_STORED_TEXT_CHARS)
    } catch (e: Exception) {
      Log.w(TAG, "read failed for ${file.name}: ${e.message}")
      null
    }
  }

  private fun readBoundedText(file: File): String =
    file.inputStream().use { input ->
      val bytes = input.readNBytes(MAX_TEXT_BYTES.toInt())
      String(bytes, Charsets.UTF_8)
    }
}
