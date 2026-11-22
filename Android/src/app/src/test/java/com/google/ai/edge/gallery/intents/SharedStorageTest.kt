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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedStorageTest {
  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun resolveWithinSharedRoot_empty_path_is_root() {
    val root = tempFolder.newFolder("shared")
    assertEquals(root.canonicalFile, SharedStorage.resolveWithinSharedRoot(root, ""))
    assertEquals(root.canonicalFile, SharedStorage.resolveWithinSharedRoot(root, "/"))
  }

  @Test
  fun resolveWithinSharedRoot_resolves_relative_path() {
    val root = tempFolder.newFolder("shared")
    assertEquals(
      File(root, "Download/notes.txt").canonicalFile,
      SharedStorage.resolveWithinSharedRoot(root, "Download/notes.txt"),
    )
  }

  @Test(expected = SecurityException::class)
  fun resolveWithinSharedRoot_rejects_parent_escape() {
    val root = tempFolder.newFolder("shared")
    SharedStorage.resolveWithinSharedRoot(root, "../outside.txt")
  }

  @Test(expected = SecurityException::class)
  fun resolveWithinSharedRoot_rejects_deep_escape() {
    val root = tempFolder.newFolder("shared")
    SharedStorage.resolveWithinSharedRoot(root, "Download/../../outside.txt")
  }

  @Test
  fun resolveWithinSharedRoot_normalizes_leading_slash() {
    val root = tempFolder.newFolder("shared")
    assertEquals(
      File(root, "DCIM").canonicalFile,
      SharedStorage.resolveWithinSharedRoot(root, "/DCIM"),
    )
  }
}