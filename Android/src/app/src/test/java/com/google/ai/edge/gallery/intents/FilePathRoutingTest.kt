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
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Regression tests for path routing: absolute device paths emitted by the model must reach shared
 * storage instead of being silently re-rooted into the agent sandbox.
 */
class FilePathRoutingTest {
  @get:Rule val temp = TemporaryFolder()

  private val sharedRoot = File("/storage/emulated/0")

  private fun sandboxRoot(): File = temp.newFolder("agent_files")

  private fun route(root: File, path: String, directory: String? = null): RoutedPath =
    FilePathRouting.route(root, sharedRoot, path, directory)

  @Test
  fun relative_path_stays_in_sandbox() {
    val routed = route(sandboxRoot(), "notes/todo.txt")
    assertEquals(FileLocation.SANDBOX, routed.location)
    assertEquals("notes/todo.txt", routed.path)
  }

  @Test
  fun empty_path_addresses_sandbox_root() {
    val routed = route(sandboxRoot(), "")
    assertEquals(FileLocation.SANDBOX, routed.location)
    assertEquals("", routed.path)
  }

  @Test
  fun absolute_sandbox_path_is_relativized() {
    val root = sandboxRoot()
    val routed = route(root, File(root, "notes/todo.txt").absolutePath)
    assertEquals(FileLocation.SANDBOX, routed.location)
    assertEquals("notes/todo.txt", routed.path)
  }

  @Test
  fun absolute_sandbox_root_resolves_to_empty_path() {
    val root = sandboxRoot()
    val routed = route(root, root.absolutePath)
    assertEquals(FileLocation.SANDBOX, routed.location)
    assertEquals("", routed.path)
  }

  @Test
  fun sdcard_alias_routes_to_device_storage() {
    val routed = route(sandboxRoot(), "/sdcard/Download/report.log")
    assertEquals(FileLocation.DEVICE, routed.location)
    assertEquals("Download/report.log", routed.path)
  }

  @Test
  fun emulated_storage_path_routes_to_device_storage() {
    val routed = route(sandboxRoot(), "/storage/emulated/0/Download/report.log")
    assertEquals(FileLocation.DEVICE, routed.location)
    assertEquals("Download/report.log", routed.path)
  }

  @Test
  fun self_primary_alias_routes_to_device_storage() {
    val routed = route(sandboxRoot(), "/storage/self/primary/DCIM")
    assertEquals(FileLocation.DEVICE, routed.location)
    assertEquals("DCIM", routed.path)
  }

  @Test
  fun device_root_aliases_resolve_to_empty_path() {
    val root = sandboxRoot()
    for (path in listOf("/sdcard", "/sdcard/", "/storage/emulated/0")) {
      val routed = route(root, path)
      assertEquals(path, FileLocation.DEVICE, routed.location)
      assertEquals(path, "", routed.path)
    }
  }

  @Test
  fun explicit_device_directory_wins_over_path_shape() {
    val routed = route(sandboxRoot(), "Download/report.log", directory = "device")
    assertEquals(FileLocation.DEVICE, routed.location)
    assertEquals("Download/report.log", routed.path)
    assertEquals("device", routed.directory)
  }

  @Test
  fun explicit_granted_directory_is_preserved() {
    val routed = route(sandboxRoot(), "out.txt", directory = "MyFolder")
    assertEquals(FileLocation.GRANTED_DIRECTORY, routed.location)
    assertEquals("out.txt", routed.path)
    assertEquals("MyFolder", routed.directory)
  }

  @Test
  fun absolute_path_outside_shared_storage_stays_sandbox_relative() {
    val routed = route(sandboxRoot(), "/data/local/tmp/x.txt")
    assertEquals(FileLocation.SANDBOX, routed.location)
    assertEquals("/data/local/tmp/x.txt", routed.path)
  }

  @Test
  fun traversal_in_device_path_is_rejected_by_shared_root_resolution() {
    val routed = route(sandboxRoot(), "/sdcard/../data/secret.txt")
    assertEquals(FileLocation.DEVICE, routed.location)
    assertThrows(SecurityException::class.java) {
      SharedStorage.resolveWithinSharedRoot(sharedRoot, routed.path)
    }
  }

  @Test
  fun device_relative_path_helper_ignores_relative_input() {
    assertNull(FilePathRouting.deviceRelativePath(sharedRoot, "Download/x.txt"))
    assertNull(FilePathRouting.deviceRelativePath(sharedRoot, ""))
  }

  @Test
  fun sandbox_relative_path_helper_ignores_relative_input() {
    assertNull(FilePathRouting.sandboxRelativePath(sandboxRoot(), "notes/x.txt"))
  }
}