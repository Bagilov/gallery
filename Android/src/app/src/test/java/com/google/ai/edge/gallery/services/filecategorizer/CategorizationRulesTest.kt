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

package com.google.ai.edge.gallery.services.filecategorizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for the deterministic extension rules; no model or Android context involved. */
class CategorizationRulesTest {
  @Test
  fun classify_archives_by_extension() {
    assertEquals(FileCategory.ARCHIVES, CategorizationRules.classify("photos.zip"))
    assertEquals(FileCategory.ARCHIVES, CategorizationRules.classify("backup.tar.gz"))
    assertEquals(FileCategory.ARCHIVES, CategorizationRules.classify("image.ISO"))
  }

  @Test
  fun classify_installers_by_extension() {
    assertEquals(FileCategory.INSTALLERS, CategorizationRules.classify("app.apk"))
    assertEquals(FileCategory.INSTALLERS, CategorizationRules.classify("setup.exe"))
    assertEquals(FileCategory.INSTALLERS, CategorizationRules.classify("game.xapk"))
  }

  @Test
  fun classify_media_by_extension() {
    assertEquals(FileCategory.MEDIA, CategorizationRules.classify("photo.jpg"))
    assertEquals(FileCategory.MEDIA, CategorizationRules.classify("clip.mp4"))
    assertEquals(FileCategory.MEDIA, CategorizationRules.classify("song.mp3"))
    assertEquals(FileCategory.MEDIA, CategorizationRules.classify("pic.HEIC"))
  }

  @Test
  fun classify_leaves_documents_and_unknown_to_model() {
    assertNull(CategorizationRules.classify("report.pdf"))
    assertNull(CategorizationRules.classify("contract.docx"))
    assertNull(CategorizationRules.classify("mystery.bin"))
    assertNull(CategorizationRules.classify("noextension"))
  }

  @Test
  fun extensionOf_lowercases_and_handles_missing_dot() {
    assertEquals("pdf", CategorizationRules.extensionOf("Report.PDF"))
    assertEquals("", CategorizationRules.extensionOf("noextension"))
    assertEquals("gz", CategorizationRules.extensionOf("a.tar.gz"))
  }

  @Test
  fun fallback_keeps_documents_and_defaults_other() {
    assertEquals(FileCategory.DOCUMENTS, CategorizationRules.fallback("report.pdf"))
    assertEquals(FileCategory.DOCUMENTS, CategorizationRules.fallback("notes.txt"))
    assertEquals(FileCategory.OTHER, CategorizationRules.fallback("mystery.bin"))
  }

  @Test
  fun isTextLike_only_for_readable_text() {
    assertTrue(CategorizationRules.isTextLike("notes.txt"))
    assertTrue(CategorizationRules.isTextLike("data.csv"))
    assertFalse(CategorizationRules.isTextLike("photo.jpg"))
    assertFalse(CategorizationRules.isTextLike("app.apk"))
  }

  @Test
  fun fromFolderName_is_case_insensitive_and_trims() {
    assertEquals(FileCategory.PERSONAL, FileCategory.fromFolderName("personal"))
    assertEquals(FileCategory.ARCHIVES, FileCategory.fromFolderName(" Archives "))
    assertNull(FileCategory.fromFolderName("Nonsense"))
  }
}