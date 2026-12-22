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
 * Unit tests for the pure mkdir/move path logic shared by the sandbox and device-storage intents.
 * A temporary folder stands in for the storage root, so no Android context or permission is needed.
 */
class FileStructureOperationsTest {
  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun makeDirectory_creates_nested_folders() {
    val root = tempFolder.newFolder("root")
    val created = makeDirectoryWithinRoot(root, "Archives/2026/raw")
    assertEquals("Archives/2026/raw", created)
    assertTrue(File(root, "Archives/2026/raw").isDirectory)
  }

  @Test
  fun makeDirectory_existing_folder_is_noop_success() {
    val root = tempFolder.newFolder("root")
    File(root, "Documents").mkdirs()
    assertEquals("Documents", makeDirectoryWithinRoot(root, "Documents"))
    assertTrue(File(root, "Documents").isDirectory)
  }

  @Test(expected = IllegalArgumentException::class)
  fun makeDirectory_rejects_empty_path() {
    makeDirectoryWithinRoot(tempFolder.newFolder("root"), "  ")
  }

  @Test(expected = IllegalArgumentException::class)
  fun makeDirectory_rejects_path_occupied_by_file() {
    val root = tempFolder.newFolder("root")
    File(root, "notes.txt").writeText("hi")
    makeDirectoryWithinRoot(root, "notes.txt")
  }

  @Test(expected = SecurityException::class)
  fun makeDirectory_rejects_parent_escape() {
    makeDirectoryWithinRoot(tempFolder.newFolder("root"), "../outside")
  }

  @Test
  fun moveFile_moves_file_into_existing_folder() {
    val root = tempFolder.newFolder("root")
    File(root, "Download").mkdirs()
    File(root, "Download/app.apk").writeText("binary")
    File(root, "Installers").mkdirs()
    val moved = moveFileWithinRoot(root, "Download/app.apk", "Installers/app.apk")
    assertEquals("Installers/app.apk", moved)
    assertFalse(File(root, "Download/app.apk").exists())
    assertEquals("binary", File(root, "Installers/app.apk").readText())
  }

  @Test
  fun moveFile_creates_missing_destination_parents() {
    val root = tempFolder.newFolder("root")
    File(root, "a.pdf").writeText("doc")
    val moved = moveFileWithinRoot(root, "a.pdf", "Documents/reports/a.pdf")
    assertEquals("Documents/reports/a.pdf", moved)
    assertEquals("doc", File(root, "Documents/reports/a.pdf").readText())
  }

  @Test
  fun moveFile_renames_file() {
    val root = tempFolder.newFolder("root")
    File(root, "old.txt").writeText("x")
    assertEquals("new.txt", moveFileWithinRoot(root, "old.txt", "new.txt"))
    assertFalse(File(root, "old.txt").exists())
    assertEquals("x", File(root, "new.txt").readText())
  }

  @Test
  fun moveFile_moves_directory_recursively() {
    val root = tempFolder.newFolder("root")
    File(root, "scan/sub").mkdirs()
    File(root, "scan/sub/page.jpg").writeText("img")
    val moved = moveFileWithinRoot(root, "scan", "Documents/scan")
    assertEquals("Documents/scan", moved)
    assertFalse(File(root, "scan").exists())
    assertEquals("img", File(root, "Documents/scan/sub/page.jpg").readText())
  }

  @Test
  fun moveFile_handles_names_with_spaces_and_unicode() {
    val root = tempFolder.newFolder("root")
    File(root, "Download").mkdirs()
    File(root, "Download/02 А А 7592505.pdf").writeText("pdf")
    File(root, "Documents").mkdirs()
    val moved = moveFileWithinRoot(root, "Download/02 А А 7592505.pdf", "Documents/02 А А 7592505.pdf")
    assertEquals("Documents/02 А А 7592505.pdf", moved)
    assertEquals("pdf", File(root, "Documents/02 А А 7592505.pdf").readText())
  }

  @Test(expected = IllegalArgumentException::class)
  fun moveFile_rejects_missing_source() {
    val root = tempFolder.newFolder("root")
    moveFileWithinRoot(root, "ghost.txt", "Documents/ghost.txt")
  }

  @Test(expected = IllegalArgumentException::class)
  fun moveFile_rejects_existing_destination() {
    val root = tempFolder.newFolder("root")
    File(root, "a.txt").writeText("a")
    File(root, "b.txt").writeText("b")
    moveFileWithinRoot(root, "a.txt", "b.txt")
  }

  @Test(expected = SecurityException::class)
  fun moveFile_rejects_moving_root() {
    val root = tempFolder.newFolder("root")
    moveFileWithinRoot(root, "", "elsewhere")
  }

  @Test(expected = IllegalArgumentException::class)
  fun moveFile_rejects_move_into_itself() {
    val root = tempFolder.newFolder("root")
    File(root, "folder").mkdirs()
    moveFileWithinRoot(root, "folder", "folder/inner")
  }

  @Test(expected = SecurityException::class)
  fun moveFile_rejects_parent_escape() {
    val root = tempFolder.newFolder("root")
    File(root, "a.txt").writeText("a")
    moveFileWithinRoot(root, "a.txt", "../outside.txt")
  }

  @Test
  fun moveBatch_moves_all_files_into_folder() {
    val root = tempFolder.newFolder("root")
    File(root, "Download").mkdirs()
    File(root, "Download/a.pdf").writeText("a")
    File(root, "Download/b.zip").writeText("b")
    File(root, "Archives").mkdirs()
    val result = moveBatchWithinRoot(root, listOf("Download/a.pdf", "Download/b.zip"), "Archives")
    assertEquals(listOf("Archives/a.pdf", "Archives/b.zip"), result.moved)
    assertTrue(result.failures.isEmpty())
    assertEquals("a", File(root, "Archives/a.pdf").readText())
    assertEquals("b", File(root, "Archives/b.zip").readText())
    assertFalse(File(root, "Download/a.pdf").exists())
  }

  @Test
  fun moveBatch_creates_missing_destination_folder() {
    val root = tempFolder.newFolder("root")
    File(root, "x.apk").writeText("apk")
    val result = moveBatchWithinRoot(root, listOf("x.apk"), "Installers")
    assertEquals(listOf("Installers/x.apk"), result.moved)
    assertTrue(File(root, "Installers").isDirectory)
  }

  @Test
  fun moveBatch_keeps_going_when_one_source_is_missing() {
    val root = tempFolder.newFolder("root")
    File(root, "real.txt").writeText("ok")
    val result = moveBatchWithinRoot(root, listOf("ghost.txt", "real.txt"), "Box")
    assertEquals(listOf("Box/real.txt"), result.moved)
    assertEquals(1, result.failures.size)
    assertEquals("ghost.txt", result.failures[0].source)
    assertEquals("ok", File(root, "Box/real.txt").readText())
  }

  @Test
  fun moveBatch_reports_name_collision_without_overwriting() {
    val root = tempFolder.newFolder("root")
    File(root, "src").mkdirs()
    File(root, "src/same.txt").writeText("new")
    File(root, "Box").mkdirs()
    File(root, "Box/same.txt").writeText("existing")
    val result = moveBatchWithinRoot(root, listOf("src/same.txt"), "Box")
    assertTrue(result.moved.isEmpty())
    assertTrue(result.failures.isEmpty())
    assertEquals(listOf("src/same.txt"), result.skipped)
    assertEquals("existing", File(root, "Box/same.txt").readText())
    assertEquals("new", File(root, "src/same.txt").readText())
  }

  @Test
  fun moveBatch_separates_moved_skipped_and_failed() {
    val root = tempFolder.newFolder("root")
    File(root, "src").mkdirs()
    File(root, "src/fresh.txt").writeText("fresh")
    File(root, "src/dup.txt").writeText("new")
    File(root, "Box").mkdirs()
    File(root, "Box/dup.txt").writeText("existing")
    val result =
      moveBatchWithinRoot(root, listOf("src/fresh.txt", "src/dup.txt", "src/ghost.txt"), "Box")
    assertEquals(listOf("Box/fresh.txt"), result.moved)
    assertEquals(listOf("src/dup.txt"), result.skipped)
    assertEquals(1, result.failures.size)
    assertEquals("src/ghost.txt", result.failures[0].source)
    assertEquals("existing", File(root, "Box/dup.txt").readText())
  }

  @Test
  fun moveBatch_handles_unicode_and_space_names() {
    val root = tempFolder.newFolder("root")
    File(root, "Download").mkdirs()
    File(root, "Download/02 А А 7592505.pdf").writeText("pdf")
    val result = moveBatchWithinRoot(root, listOf("Download/02 А А 7592505.pdf"), "Personal")
    assertEquals(listOf("Personal/02 А А 7592505.pdf"), result.moved)
    assertEquals("pdf", File(root, "Personal/02 А А 7592505.pdf").readText())
  }

  @Test
  fun moveBatch_empty_sources_moves_nothing() {
    val root = tempFolder.newFolder("root")
    val result = moveBatchWithinRoot(root, emptyList(), "Box")
    assertTrue(result.moved.isEmpty())
    assertTrue(result.failures.isEmpty())
  }

  @Test(expected = IllegalArgumentException::class)
  fun moveBatch_rejects_empty_destination() {
    moveBatchWithinRoot(tempFolder.newFolder("root"), listOf("a.txt"), "  ")
  }

  @Test(expected = IllegalArgumentException::class)
  fun moveBatch_rejects_destination_that_is_a_file() {
    val root = tempFolder.newFolder("root")
    File(root, "a.txt").writeText("a")
    File(root, "blocker").writeText("file")
    moveBatchWithinRoot(root, listOf("a.txt"), "blocker")
  }

  @Test(expected = SecurityException::class)
  fun moveBatch_rejects_destination_escape() {
    val root = tempFolder.newFolder("root")
    File(root, "a.txt").writeText("a")
    moveBatchWithinRoot(root, listOf("a.txt"), "../outside")
  }
}