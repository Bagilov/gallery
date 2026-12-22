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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Unit tests for the pure duplicate-detection logic behind the `find_duplicates` intent. A temporary
 * folder stands in for the storage root, so no Android context or permission is needed.
 */
class FileDuplicateHandlerTest {
  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun findDuplicates_groups_identical_content() {
    val root = tempFolder.newFolder("root")
    File(root, "a.txt").writeText("same content")
    File(root, "b.txt").writeText("same content")
    val groups = findDuplicatesWithinRoot(root, "")
    assertEquals(1, groups.size)
    assertEquals(listOf("a.txt", "b.txt"), groups[0].paths)
  }

  @Test
  fun findDuplicates_same_size_different_content_not_grouped() {
    val root = tempFolder.newFolder("root")
    File(root, "a.txt").writeText("aaaa")
    File(root, "b.txt").writeText("bbbb")
    assertTrue(findDuplicatesWithinRoot(root, "").isEmpty())
  }

  @Test
  fun findDuplicates_unique_files_produce_no_groups() {
    val root = tempFolder.newFolder("root")
    File(root, "a.txt").writeText("one")
    File(root, "b.txt").writeText("two different")
    assertTrue(findDuplicatesWithinRoot(root, "").isEmpty())
  }

  @Test
  fun findDuplicates_scans_nested_directories() {
    val root = tempFolder.newFolder("root")
    File(root, "sub").mkdirs()
    File(root, "a.txt").writeText("dup")
    File(root, "sub/c.txt").writeText("dup")
    val groups = findDuplicatesWithinRoot(root, "")
    assertEquals(1, groups.size)
    assertEquals(listOf("a.txt", "sub/c.txt"), groups[0].paths)
  }

  @Test
  fun findDuplicates_ignores_empty_and_hidden_files() {
    val root = tempFolder.newFolder("root")
    File(root, "e1.txt").writeText("")
    File(root, "e2.txt").writeText("")
    File(root, ".h1.txt").writeText("hidden")
    File(root, ".h2.txt").writeText("hidden")
    assertTrue(findDuplicatesWithinRoot(root, "").isEmpty())
  }

  @Test
  fun findDuplicates_confines_to_scope() {
    val root = tempFolder.newFolder("root")
    File(root, "sub").mkdirs()
    File(root, "sub/a.txt").writeText("dup")
    File(root, "sub/b.txt").writeText("dup")
    File(root, "c.txt").writeText("dup")
    val groups = findDuplicatesWithinRoot(root, "sub")
    assertEquals(1, groups.size)
    assertEquals(listOf("sub/a.txt", "sub/b.txt"), groups[0].paths)
  }

  @Test
  fun findDuplicates_orders_groups_by_size_descending() {
    val root = tempFolder.newFolder("root")
    File(root, "small1.txt").writeText("ab")
    File(root, "small2.txt").writeText("ab")
    File(root, "big1.txt").writeText("abcdefghij")
    File(root, "big2.txt").writeText("abcdefghij")
    val groups = findDuplicatesWithinRoot(root, "")
    assertEquals(2, groups.size)
    assertTrue(groups[0].sizeBytes > groups[1].sizeBytes)
  }

  @Test(expected = IllegalArgumentException::class)
  fun findDuplicates_rejects_missing_scope() {
    findDuplicatesWithinRoot(tempFolder.newFolder("root"), "nope")
  }

  @Test(expected = SecurityException::class)
  fun findDuplicates_rejects_parent_escape() {
    findDuplicatesWithinRoot(tempFolder.newFolder("root"), "../outside")
  }
}