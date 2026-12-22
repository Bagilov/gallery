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
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for batch prompt construction and tolerant JSON reply parsing. */
class CategorizationPromptTest {
  private val candidates =
    listOf(
      FileCandidate("Download/passport.pdf", "passport.pdf", 120_000),
      FileCandidate("Download/notes.txt", "notes.txt", 400),
    )

  @Test
  fun build_lists_paths_and_category_folders() {
    val prompt = CategorizationPrompt.build(candidates)
    assertTrue(prompt.contains("Download/passport.pdf"))
    assertTrue(prompt.contains("Download/notes.txt"))
    assertTrue(prompt.contains("Personal"))
    assertTrue(prompt.contains("JSON object"))
  }

  @Test
  fun build_includes_snippet_when_present() {
    val prompt =
      CategorizationPrompt.build(candidates, mapOf("Download/notes.txt" to "meeting agenda"))
    assertTrue(prompt.contains("snippet=\"meeting agenda\""))
  }

  @Test
  fun build_omits_blank_snippet_and_flattens_newlines() {
    val prompt =
      CategorizationPrompt.build(candidates, mapOf("Download/notes.txt" to "line1\nline2"))
    assertTrue(prompt.contains("line1 line2"))
    val blank = CategorizationPrompt.build(candidates, mapOf("Download/notes.txt" to "  "))
    assertFalse(blank.contains("snippet="))
  }

  @Test
  fun parse_clean_json_object() {
    val raw = """{"Download/passport.pdf":"Personal","Download/notes.txt":"Documents"}"""
    val parsed = CategorizationPrompt.parse(raw)
    assertEquals(FileCategory.PERSONAL, parsed["Download/passport.pdf"])
    assertEquals(FileCategory.DOCUMENTS, parsed["Download/notes.txt"])
  }

  @Test
  fun parse_tolerates_prose_and_code_fences() {
    val raw =
      "Here is the result:\n```json\n{\"a.pdf\":\"Archives\"}\n```\nHope that helps."
    assertEquals(FileCategory.ARCHIVES, CategorizationPrompt.parse(raw)["a.pdf"])
  }

  @Test
  fun parse_is_case_insensitive_on_folder_names() {
    val parsed = CategorizationPrompt.parse("""{"x.apk":"installers","y.zip":"ARCHIVES"}""")
    assertEquals(FileCategory.INSTALLERS, parsed["x.apk"])
    assertEquals(FileCategory.ARCHIVES, parsed["y.zip"])
  }

  @Test
  fun parse_drops_unknown_folder_names() {
    val parsed = CategorizationPrompt.parse("""{"a.pdf":"Personal","b.bin":"Galaxy"}""")
    assertEquals(1, parsed.size)
    assertEquals(FileCategory.PERSONAL, parsed["a.pdf"])
  }

  @Test
  fun parse_returns_empty_on_malformed_or_missing_json() {
    assertTrue(CategorizationPrompt.parse("no json here").isEmpty())
    assertTrue(CategorizationPrompt.parse("{broken").isEmpty())
    assertTrue(CategorizationPrompt.parse("").isEmpty())
  }
}