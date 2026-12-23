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

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextRagFilesTest {
  private fun docx(documentXml: String): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
      zip.putNextEntry(ZipEntry("word/document.xml"))
      zip.write(documentXml.toByteArray(Charsets.UTF_8))
      zip.closeEntry()
    }
    return out.toByteArray()
  }

  @Test
  fun classifies_supported_text_and_scan_extensions() {
    assertTrue(TextRagFiles.isTextFile("notes.MD"))
    assertTrue(TextRagFiles.isTextFile("report.docx"))
    assertTrue(TextRagFiles.isTextFile("script.kt"))
    assertTrue(TextRagFiles.isPdfFile("scan.PDF"))
    assertTrue(TextRagFiles.isImageFile("photo.JPEG"))
    assertTrue(TextRagFiles.isScanFile("page1.png"))
    assertFalse(TextRagFiles.isSupported("movie.mp4"))
    assertFalse(TextRagFiles.isTextFile("archive.zip"))
  }

  @Test
  fun doc_id_is_stable_and_path_specific() {
    val a1 = TextRagFiles.docId("file", "/sdcard/Documents/a.txt")
    val a2 = TextRagFiles.docId("file", "/sdcard/Documents/a.txt")
    val b = TextRagFiles.docId("file", "/sdcard/Documents/b.txt")
    assertEquals(a1, a2)
    assertNotEquals(a1, b)
    assertTrue(a1.startsWith("file_"))
    assertEquals(5 + 16, a1.length)
  }

  @Test
  fun extracts_docx_paragraphs_tabs_and_entities() {
    val xml =
      "<w:document><w:body>" +
        "<w:p><w:r><w:t>Договор &amp; счёт № 5</w:t></w:r></w:p>" +
        "<w:p><w:r><w:t>Цена &lt; 100 ₽</w:t><w:tab/><w:t>итого</w:t></w:r></w:p>" +
        "<w:p><w:r><w:t>Код: &#x41F;&#1088;&#1080;&#1074;&#1077;&#1090;</w:t></w:r></w:p>" +
        "</w:body></w:document>"
    val text = TextRagFiles.extractDocxText(ByteArrayInputStream(docx(xml)))
    assertEquals("Договор & счёт № 5\nЦена < 100 ₽\tитого\nКод: Привет", text)
  }

  @Test
  fun extract_docx_returns_blank_without_document_xml() {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
      zip.putNextEntry(ZipEntry("other.txt"))
      zip.write("x".toByteArray())
      zip.closeEntry()
    }
    assertEquals("", TextRagFiles.extractDocxText(ByteArrayInputStream(out.toByteArray())))
  }

  @Test
  fun content_signature_changes_when_file_changes() {
    val dir = File(System.getProperty("java.io.tmpdir"), "textrag-signature-${System.nanoTime()}")
    dir.mkdirs()
    try {
      val file = File(dir, "a.txt")
      file.writeText("hello world")
      val first = TextRagFiles.contentSignature(file)
      val same = TextRagFiles.contentSignature(file)
      assertEquals(first, same)
      file.writeText("hello changed")
      assertNotEquals(first, TextRagFiles.contentSignature(file))
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun select_top_hits_keeps_best_chunk_per_document() {
    val docA = doc("docA", "one.txt")
    val docB = doc("docB", "two.txt")
    val scored =
      listOf(
        ScoredChunk(TextChunk("docA#0", "docA", 0, "a0", floatArrayOf(1f)), docA, 0.5),
        ScoredChunk(TextChunk("docA#1", "docA", 1, "a1", floatArrayOf(1f)), docA, 0.9),
        ScoredChunk(TextChunk("docB#0", "docB", 0, "b0", floatArrayOf(1f)), docB, 0.7),
      )
    val hits = TextRagFiles.selectTopHits(scored, topK = 2)
    assertEquals(listOf("docA", "docB"), hits.map { it.doc.id })
    assertEquals("a1", hits.first().chunk.text)
    assertEquals(1, TextRagFiles.selectTopHits(scored, topK = 1).size)
  }

  @Test
  fun best_prompt_score_normalizes_and_picks_highest_prompt() {
    val prompts =
      listOf(
        "document" to floatArrayOf(1f, 0f),
        "screenshot" to floatArrayOf(2f, 0f),
        "landscape" to floatArrayOf(0f, 1f),
      )
    val (score, prompt) = TextRagFiles.bestPromptScore(floatArrayOf(3f, 0f), prompts)
    assertEquals("document", prompt)
    assertEquals(1.0, score, 1e-9)
    val (lowScore, lowPrompt) = TextRagFiles.bestPromptScore(floatArrayOf(0f, 5f), prompts)
    assertEquals("landscape", lowPrompt)
    assertEquals(1.0, lowScore, 1e-9)
  }

  @Test
  fun cosine_and_snippet_handle_basic_cases() {
    assertEquals(1.0, TextRagFiles.cosine(floatArrayOf(1f, 2f), floatArrayOf(1f, 2f)), 1e-9)
    assertEquals(0.0, TextRagFiles.cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-9)
    assertEquals(0.0, TextRagFiles.cosine(floatArrayOf(0f, 0f), floatArrayOf(1f, 1f)), 1e-9)
    assertEquals("a b", TextRagFiles.snippet("  a\n\n b  "))
    val long = TextRagFiles.snippet("word ".repeat(20), maxChars = 10)
    assertTrue(long.endsWith("…"))
    assertTrue(long.length <= 11)
  }

  @Test
  fun normalize_tags_trims_hashes_dedupes_and_drops_blanks() {
    assertEquals(
      listOf("invoice", "tax"),
      TextRagFiles.normalizeTags(listOf(" #invoice ", "", "tax", "invoice", "#")),
    )
  }

  private fun doc(id: String, title: String) =
    TextDoc(
      id = id,
      uri = "/tmp/$title",
      kind = TextRagFiles.KIND_TEXT,
      title = title,
      source = "sandbox",
      dateMs = 0L,
      text = "text",
      tags = emptyList(),
      contentHash = "",
      sizeBytes = 0L,
    )
}
