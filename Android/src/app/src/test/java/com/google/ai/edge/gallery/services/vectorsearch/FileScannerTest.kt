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

package com.google.ai.edge.gallery.services.vectorsearch

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileScannerTest {
  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var root: File

  @Before
  fun setUp() {
    root = tempFolder.newFolder("root")
  }

  @Test
  fun scan_keeps_text_files_and_skips_other_extensions() {
    File(root, "a.txt").writeText("hello")
    File(root, "b.md").writeText("# hi")
    File(root, "image.png").writeBytes(byteArrayOf(1, 2, 3))
    val names = FileScanner.scan(listOf(root)).map { it.name }.toSet()
    assertEquals(setOf("a.txt", "b.md"), names)
  }

  @Test
  fun scan_skips_hidden_files_and_directories() {
    File(root, ".hidden.txt").writeText("secret")
    File(root, ".git").mkdirs()
    File(root, ".git/config.txt").writeText("x")
    File(root, "visible.txt").writeText("ok")
    val names = FileScanner.scan(listOf(root)).map { it.name }
    assertEquals(listOf("visible.txt"), names)
  }

  @Test
  fun scan_skips_empty_and_oversized_files() {
    File(root, "empty.txt").writeText("")
    val big = File(root, "big.txt")
    big.writeBytes(ByteArray((FileScanner.MAX_FILE_BYTES + 1).toInt()))
    File(root, "ok.txt").writeText("content")
    val names = FileScanner.scan(listOf(root)).map { it.name }
    assertEquals(listOf("ok.txt"), names)
  }

  @Test
  fun fingerprint_changes_when_content_changes() {
    val file = File(root, "a.txt")
    file.writeText("first")
    val before = FileScanner.fingerprint(file)
    file.writeText("second version")
    val after = FileScanner.fingerprint(file)
    assertNotNull(before)
    assertNotNull(after)
    assertNotEquals(before!!.contentHash, after!!.contentHash)
  }

  @Test
  fun readText_returns_utf8_content() {
    val file = File(root, "a.txt")
    file.writeText("привет world")
    assertEquals("привет world", FileScanner.readText(file))
  }

  @Test
  fun scan_respects_max_files() {
    repeat(10) { File(root, "f$it.txt").writeText("x") }
    assertTrue(FileScanner.scan(listOf(root), maxFiles = 3).size <= 3)
  }
}
