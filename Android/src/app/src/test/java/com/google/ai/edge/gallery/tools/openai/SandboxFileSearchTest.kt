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

package com.google.ai.edge.gallery.tools.openai

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SandboxFileSearchTest {
  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var root: File

  @Before
  fun setUp() {
    root = tempFolder.newFolder("sandbox")
  }

  @Test
  fun search_matches_file_content_with_line_number() {
    File(root, "notes.txt").writeText("first line\nneedle here\nlast line")
    val hits = SandboxFileSearch.searchInRoot(root, "needle", "", 10)
    assertEquals(1, hits.size)
    assertEquals("notes.txt", hits[0].path)
    assertEquals(2, hits[0].line)
    assertTrue(hits[0].snippet.contains("needle"))
  }

  @Test
  fun search_matches_file_names() {
    File(root, "report-2026.txt").writeText("nothing relevant")
    val hits = SandboxFileSearch.searchInRoot(root, "report", "", 10)
    assertEquals(1, hits.size)
    assertEquals(0, hits[0].line)
  }

  @Test
  fun search_is_case_insensitive() {
    File(root, "a.txt").writeText("HELLO world")
    assertEquals(1, SandboxFileSearch.searchInRoot(root, "hello", "", 10).size)
  }

  @Test
  fun search_respects_max_results() {
    File(root, "many.txt").writeText((1..30).joinToString("\n") { "match $it" })
    assertEquals(5, SandboxFileSearch.searchInRoot(root, "match", "", 5).size)
  }

  @Test
  fun search_empty_query_returns_nothing() {
    File(root, "a.txt").writeText("x")
    assertTrue(SandboxFileSearch.searchInRoot(root, "", "", 10).isEmpty())
    assertTrue(SandboxFileSearch.searchInRoot(root, "   ", "", 10).isEmpty())
  }

  @Test
  fun search_scopes_to_base_path() {
    File(root, "sub").mkdirs()
    File(root, "sub/inner.txt").writeText("target")
    File(root, "outer.txt").writeText("target")
    val hits = SandboxFileSearch.searchInRoot(root, "target", "sub", 10)
    assertEquals(1, hits.size)
    assertEquals("sub/inner.txt", hits[0].path)
  }

  @Test(expected = SecurityException::class)
  fun search_rejects_traversal_base_path() {
    SandboxFileSearch.searchInRoot(root, "x", "../", 10)
  }

  @Test
  fun search_skips_oversized_files() {
    val big = File(root, "big.txt")
    big.writeText("x".repeat(512_001) + "needle")
    assertTrue(SandboxFileSearch.searchInRoot(root, "needle", "", 10).isEmpty())
  }
}