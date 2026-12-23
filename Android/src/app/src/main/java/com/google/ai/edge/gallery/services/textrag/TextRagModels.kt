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

import com.google.ai.edge.gallery.services.vectorsearch.FileScanner
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.sqrt

/** One indexed text document: a note, a text file or an OCR-recognized scan/PDF. */
data class TextDoc(
  val id: String,
  val uri: String,
  val kind: String,
  val title: String,
  val source: String,
  val dateMs: Long,
  val text: String,
  val tags: List<String>,
  val contentHash: String,
  val sizeBytes: Long,
  val pageCount: Int = 0,
  val chunkCount: Int = 0,
  val updatedMs: Long = 0L,
)

/** One embedded chunk of a [TextDoc]. */
data class TextChunk(
  val id: String,
  val docId: String,
  val index: Int,
  val text: String,
  val embedding: FloatArray,
)

/** A chunk-level search match paired with its document. */
data class ScoredChunk(val chunk: TextChunk, val doc: TextDoc, val score: Double)

/**
 * Pure (Android-free) helpers for the text/notes/scans RAG: file classification, stable ids,
 * change signatures, DOCX text extraction and chunk ranking. Unit-tested on the JVM.
 */
object TextRagFiles {
  const val KIND_NOTE = "note"
  const val KIND_TEXT = "text"
  const val KIND_SCAN = "scan"

  val TEXT_EXTENSIONS: Set<String> = FileScanner.TEXT_EXTENSIONS + setOf("docx")
  val IMAGE_EXTENSIONS: Set<String> = setOf("jpg", "jpeg", "png", "webp", "bmp", "jfif")
  private val PDF_EXTENSION = "pdf"

  private val WHITESPACE by lazy { Regex("\\s+") }
  private val TAG_STRIP by lazy { Regex("<[^>]+>") }
  private val NUMERIC_ENTITY by lazy { Regex("&#(x?)([0-9a-fA-F]+);") }

  fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.US)

  fun isTextFile(name: String): Boolean = extensionOf(name) in TEXT_EXTENSIONS

  fun isImageFile(name: String): Boolean = extensionOf(name) in IMAGE_EXTENSIONS

  fun isPdfFile(name: String): Boolean = extensionOf(name) == PDF_EXTENSION

  fun isScanFile(name: String): Boolean = isImageFile(name) || isPdfFile(name)

  fun isSupported(name: String): Boolean = isTextFile(name) || isScanFile(name)

  /** Stable document id for an absolute path: `<prefix>_<16 hex of sha1(path)>`. */
  fun docId(prefix: String, path: String): String {
    val digest = MessageDigest.getInstance("SHA-1").digest(path.toByteArray(Charsets.UTF_8))
    return "${prefix}_" + digest.joinToString("") { "%02x".format(it) }.take(16)
  }

  fun normalizeTags(tags: List<String>): List<String> =
    tags.map { it.trim().trimStart('#').trim() }.filter { it.isNotEmpty() }.distinct()

  /**
   * Cheap change-detection signature for a file: size, mtime and SHA-256 of the first 64 KB. Enough
   * to detect edits without reading multi-megabyte PDFs on every indexing pass.
   */
  fun contentSignature(file: File): String? =
    try {
      val digest = MessageDigest.getInstance("SHA-256")
      digest.update("${file.length()}:${file.lastModified()}".toByteArray(Charsets.UTF_8))
      file.inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        val read = input.read(buf)
        if (read > 0) digest.update(buf, 0, read)
      }
      digest.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
      null
    }

  fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256")
      .digest(text.toByteArray(Charsets.UTF_8))
      .joinToString("") { "%02x".format(it) }

  /** Extracts plain text from a DOCX archive (`word/document.xml`). Returns "" when absent. */
  fun extractDocxText(input: InputStream): String {
    ZipInputStream(input).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        if (entry.name == "word/document.xml") {
          return docxXmlToText(zip.readBytes().toString(Charsets.UTF_8))
        }
      }
    }
    return ""
  }

  internal fun docxXmlToText(xml: String): String {
    var s = xml.replace("<w:tab/>", "\t").replace("<w:tab />", "\t")
    s = s.replace(Regex("<w:br[^>]*/>"), "\n")
    s = s.replace("</w:p>", "\n")
    s = s.replace("</w:tr>", "\n")
    s = TAG_STRIP.replace(s, "")
    s = unescapeXml(s)
    return s.lines().joinToString("\n") { it.trimEnd() }.replace(Regex("\n{3,}"), "\n\n").trim()
  }

  private fun unescapeXml(text: String): String {
    var out = NUMERIC_ENTITY.replace(text) { match ->
      val hex = match.groupValues[1].isNotEmpty()
      val code = match.groupValues[2].toIntOrNull(if (hex) 16 else 10) ?: return@replace match.value
      if (code in 1..0x10FFFF) String(Character.toChars(code)) else match.value
    }
    out =
      out
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
    return out
  }

  /** Collapses whitespace and truncates [text] to [maxChars] for short search snippets. */
  fun snippet(text: String, maxChars: Int = 240): String {
    val clean = WHITESPACE.replace(text, " ").trim()
    return if (clean.length <= maxChars) clean else clean.take(maxChars).trimEnd() + "…"
  }

  /**
   * Keeps the single best-scoring chunk per document, sorts documents by that score and returns
   * at most [topK] hits.
   */
  fun selectTopHits(scored: List<ScoredChunk>, topK: Int): List<ScoredChunk> =
    scored
      .groupBy { it.doc.id }
      .mapNotNull { (_, list) -> list.maxByOrNull { it.score } }
      .sortedByDescending { it.score }
      .take(topK.coerceIn(1, 50))

  /** Best cosine between [image] and any of the [prompts] (prompt text + its embedding). */
  fun bestPromptScore(
    image: FloatArray,
    prompts: List<Pair<String, FloatArray>>,
  ): Pair<Double, String> {
    val img = unit(image)
    var best = -1.0
    var bestPrompt = ""
    for ((prompt, vector) in prompts) {
      val score = cosine(img, unit(vector))
      if (score > best) {
        best = score
        bestPrompt = prompt
      }
    }
    return best to bestPrompt
  }

  private fun unit(v: FloatArray): FloatArray {
    var norm = 0.0
    for (x in v) norm += x * x
    if (norm <= 0.0) return v
    val inv = (1.0 / sqrt(norm)).toFloat()
    return FloatArray(v.size) { v[it] * inv }
  }

  fun cosine(a: FloatArray, b: FloatArray): Double {
    val n = minOf(a.size, b.size)
    var dot = 0.0
    var na = 0.0
    var nb = 0.0
    for (i in 0 until n) {
      dot += a[i] * b[i]
      na += a[i] * a[i]
      nb += b[i] * b[i]
    }
    val denom = sqrt(na) * sqrt(nb)
    return if (denom == 0.0) 0.0 else dot / denom
  }
}
