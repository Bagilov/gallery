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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileSystemHandlerTest {
  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun resolveWithinRoot_returns_root_for_empty_path() {
    val root = tempFolder.newFolder("sandbox")
    assertEquals(root.canonicalFile, resolveWithinRoot(root, ""))
  }

  @Test
  fun resolveWithinRoot_resolves_simple_relative_path() {
    val root = tempFolder.newFolder("sandbox")
    val resolved = resolveWithinRoot(root, "notes/todo.txt")
    assertEquals(root.canonicalFile.resolve("notes/todo.txt"), resolved)
  }

  @Test
  fun resolveWithinRoot_treats_leading_slash_as_relative() {
    val root = tempFolder.newFolder("sandbox")
    val resolved = resolveWithinRoot(root, "/notes/todo.txt")
    assertTrue(resolved.path.startsWith(root.canonicalFile.path))
  }

  @Test
  fun resolveWithinRoot_allows_parent_segments_that_stay_inside_root() {
    val root = tempFolder.newFolder("sandbox")
    val resolved = resolveWithinRoot(root, "notes/../todo.txt")
    assertEquals(root.canonicalFile.resolve("todo.txt"), resolved)
  }

  @Test(expected = SecurityException::class)
  fun resolveWithinRoot_rejects_parent_escape() {
    val root = tempFolder.newFolder("sandbox")
    resolveWithinRoot(root, "../outside.txt")
  }

  @Test(expected = SecurityException::class)
  fun resolveWithinRoot_rejects_nested_parent_escape() {
    val root = tempFolder.newFolder("sandbox")
    resolveWithinRoot(root, "notes/../../outside.txt")
  }

  @Test(expected = SecurityException::class)
  fun resolveWithinRoot_rejects_deep_parent_escape() {
    val root = tempFolder.newFolder("sandbox")
    resolveWithinRoot(root, "../../../../etc/passwd")
  }

  @Test
  fun resolveWithinRoot_resolves_dot_and_slash_to_root() {
    val root = tempFolder.newFolder("sandbox")
    assertEquals(root.canonicalFile, resolveWithinRoot(root, "."))
    assertEquals(root.canonicalFile, resolveWithinRoot(root, "/"))
    assertEquals(root.canonicalFile, resolveWithinRoot(root, "sub/.."))
  }
}