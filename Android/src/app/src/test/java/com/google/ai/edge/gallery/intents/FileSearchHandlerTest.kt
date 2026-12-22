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

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Unit tests for the pure search logic behind the `search_files` intent. A temporary folder stands in
 * for the storage root, so no Android context or permission is needed.
 */
class FileSearchHandlerTest {
  @get:Rule val tempFolder = TemporaryFolder()

  private fun search(
    root: File,
    query: String,
    scope: String = "",
    maxResults: Int = 20,
    searchContent: Boolean = true,
    maxFiles: Int = SEARCH_MAX_SCAN_FILES,
  ): SearchOutcome = searchWithinRoot(root, query, scope, maxResults, searchContent, maxFiles)

  @Test
  fun search_matches_file_name_case_insensitively() {
    val root = tempFolder.newFolder("root")
    File(root, "Invoice_2026.pdf").writeText("binary")
    val outcome = search(root, "invoice")
    assertEquals(1, outcome.hits.size)
    assertEquals("name", outcome.hits[0].matchedIn)
    assertEquals("Invoice_2026.pdf", outcome.hits[0].path)
  }

  @Test
  fun search_matches_text_content_and_returns_snippet() {
    val root = tempFolder.newFolder("root")
    File(root, "notes.txt").writeText("The trip budget is 500 EUR")
    val outcome = search(root, "budget")
    assertEquals(1, outcome.hits.size)
    assertEquals("content", outcome.hits[0].matchedIn)
    assertTrue(outcome.hits[0].snippet.contains("budget"))
  }

  @Test
  fun search_content_disabled_matches_names_only() {
    val root = tempFolder.newFolder("root")
    File(root, "notes.txt").writeText("the budget is here")
    val outcome = search(root, "budget", searchContent = false)
    assertTrue(outcome.hits.isEmpty())
  }

  @Test
  fun search_skips_content_of_binary_extensions() {
    val root = tempFolder.newFolder("root")
    File(root, "report.pdf").writeText("secret budget inside")
    val outcome = search(root, "budget")
    assertTrue(outcome.hits.isEmpty())
  }

  @Test
  fun search_skips_hidden_files() {
    val root = tempFolder.newFolder("root")
    File(root, ".hidden_budget.txt").writeText("budget")
    val outcome = search(root, "budget")
    assertTrue(outcome.hits.isEmpty())
  }

  @Test
  fun search_respects_max_results_and_marks_truncated() {
    val root = tempFolder.newFolder("root")
    repeat(5) { File(root, "note$it.txt").writeText("budget") }
    val outcome = search(root, "budget", maxResults = 2)
    assertEquals(2, outcome.hits.size)
    assertTrue(outcome.truncated)
  }

  @Test
  fun search_respects_scan_cap_and_marks_truncated() {
    val root = tempFolder.newFolder("root")
    repeat(4) { File(root, "note$it.txt").writeText("budget") }
    val outcome = search(root, "budget", maxFiles = 2)
    assertEquals(2, outcome.scanned)
    assertTrue(outcome.truncated)
  }

  @Test
  fun search_without_cap_is_not_truncated() {
    val root = tempFolder.newFolder("root")
    File(root, "a.txt").writeText("budget")
    val outcome = search(root, "budget")
    assertFalse(outcome.truncated)
    assertEquals(1, outcome.scanned)
  }

  @Test
  fun search_confines_to_scope_subdirectory() {
    val root = tempFolder.newFolder("root")
    File(root, "sub").mkdirs()
    File(root, "sub/a.txt").writeText("budget")
    File(root, "b.txt").writeText("budget")
    val outcome = search(root, "budget", scope = "sub")
    assertEquals(1, outcome.hits.size)
    assertEquals("sub/a.txt", outcome.hits[0].path)
  }

  @Test
  fun search_returns_empty_when_nothing_matches() {
    val root = tempFolder.newFolder("root")
    File(root, "a.txt").writeText("hello")
    val outcome = search(root, "budget")
    assertTrue(outcome.hits.isEmpty())
    assertFalse(outcome.truncated)
  }

  @Test(expected = IllegalArgumentException::class)
  fun search_rejects_blank_query() {
    search(tempFolder.newFolder("root"), "   ")
  }

  @Test(expected = IllegalArgumentException::class)
  fun search_rejects_missing_scope() {
    search(tempFolder.newFolder("root"), "budget", scope = "nope")
  }

  @Test(expected = IllegalArgumentException::class)
  fun search_rejects_scope_that_is_a_file() {
    val root = tempFolder.newFolder("root")
    File(root, "a.txt").writeText("budget")
    search(root, "budget", scope = "a.txt")
  }

  @Test(expected = SecurityException::class)
  fun search_rejects_parent_escape() {
    search(tempFolder.newFolder("root"), "budget", scope = "../outside")
  }
}