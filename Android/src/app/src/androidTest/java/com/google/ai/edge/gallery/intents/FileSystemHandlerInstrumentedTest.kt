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

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Drives the file intents end-to-end against a real Android filesystem context. */
@RunWith(AndroidJUnit4::class)
class FileSystemHandlerInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  private val sandboxRoot: File
    get() {
      val base = context.getExternalFilesDir(null) ?: context.filesDir
      return File(base, "agent_files")
    }

  private fun handle(action: String, parameters: String): String =
    runBlocking {
      IntentHandler.handleAction(context, action, parameters, requestPermission = { false })
    }

  @Before
  fun cleanSandbox() {
    sandboxRoot.deleteRecursively()
  }

  @After
  fun tearDown() {
    sandboxRoot.deleteRecursively()
  }

  @Test
  fun write_then_read_round_trips_content() {
    val write = handle("write_file", """{"path":"notes/todo.txt","content":"hello"}""")
    assertTrue(write, write.startsWith("succeeded"))

    val read = handle("read_file", """{"path":"notes/todo.txt"}""")
    val json = JSONObject(read)
    assertEquals("notes/todo.txt", json.getString("path"))
    assertEquals("hello", json.getString("content"))
  }

  @Test
  fun write_append_preserves_existing_content() {
    handle("write_file", """{"path":"log.txt","content":"a"}""")
    handle("write_file", """{"path":"log.txt","content":"b","append":true}""")
    val read = handle("read_file", """{"path":"log.txt"}""")
    assertEquals("ab", JSONObject(read).getString("content"))
  }

  @Test
  fun write_overwrite_replaces_content() {
    handle("write_file", """{"path":"log.txt","content":"a"}""")
    handle("write_file", """{"path":"log.txt","content":"b"}""")
    val read = handle("read_file", """{"path":"log.txt"}""")
    assertEquals("b", JSONObject(read).getString("content"))
  }

  @Test
  fun list_files_returns_written_entries() {
    handle("write_file", """{"path":"a.txt","content":"1"}""")
    handle("write_file", """{"path":"sub/b.txt","content":"2"}""")

    val rootList = JSONObject(handle("list_files", """{"path":""}"""))
    val rootNames = rootList.getJSONArray("files").let { arr ->
      (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }
    }
    assertTrue(rootNames.contains("a.txt"))
    assertTrue(rootNames.contains("sub"))

    val subList = JSONObject(handle("list_files", """{"path":"sub"}"""))
    assertEquals(1, subList.getJSONArray("files").length())
    assertEquals("b.txt", subList.getJSONArray("files").getJSONObject(0).getString("name"))
  }

  @Test
  fun delete_removes_file() {
    handle("write_file", """{"path":"gone.txt","content":"x"}""")
    val deleted = handle("delete_file", """{"path":"gone.txt"}""")
    assertTrue(deleted, deleted.startsWith("succeeded"))

    val read = handle("read_file", """{"path":"gone.txt"}""")
    assertTrue(read, read.startsWith("failed"))
  }

  @Test
  fun read_missing_file_reports_failure() {
    val read = handle("read_file", """{"path":"nope.txt"}""")
    assertTrue(read, read.startsWith("failed"))
  }

  @Test
  fun traversal_outside_sandbox_is_rejected() {
    val read = handle("read_file", """{"path":"../../../etc/hosts"}""")
    assertTrue(read, read.startsWith("failed"))
  }

  @Test
  fun delete_root_is_rejected() {
    handle("write_file", """{"path":"keep.txt","content":"x"}""")
    assertTrue("sandbox root must exist before the attempt", sandboxRoot.exists())

    val deleted = handle("delete_file", """{"path":""}""")
    assertTrue(deleted, deleted.startsWith("failed"))
    assertTrue("sandbox root must survive", sandboxRoot.exists())
    assertTrue("existing file must survive", File(sandboxRoot, "keep.txt").exists())
  }

  @Test
  fun delete_root_bypass_variants_are_rejected() {
    handle("write_file", """{"path":"keep.txt","content":"x"}""")
    handle("write_file", """{"path":"sub/keep.txt","content":"x"}""")
    for (path in listOf(".", "/", "./", "sub/..")) {
      val deleted = handle("delete_file", """{"path":"$path"}""")
      assertTrue("must reject: $path", deleted.startsWith("failed"))
      assertTrue("sandbox root must survive: $path", sandboxRoot.exists())
      assertTrue("file must survive: $path", File(sandboxRoot, "keep.txt").exists())
    }
  }

  @Test
  fun write_file_with_unknown_directory_fails() {
    val result =
      handle("write_file", """{"path":"a.txt","content":"x","directory":"NoSuchFolder"}""")
    assertTrue(result, result.startsWith("failed"))
  }

  @Test
  fun list_save_directories_without_repository_fails() {
    val result = handle("list_save_directories", "{}")
    assertTrue(result, result.startsWith("failed"))
  }

  private fun shell(command: String): String {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.uiAutomation.executeShellCommand(command).use { pfd ->
      return java.io.FileInputStream(pfd.fileDescriptor).readBytes().toString(Charsets.UTF_8)
    }
  }

  // NOTE: toggling MANAGE_EXTERNAL_STORAGE at runtime kills the app process (the system
  // force-stops apps on all-files-access changes), so tests must not flip the appop themselves.
  // Run the suite once without the grant (denial test active) and once with the grant pre-set
  // via `adb shell appops set com.google.aiedge.gallery MANAGE_EXTERNAL_STORAGE allow`
  // (grant test active).

  @Test
  fun device_access_denied_without_grant() {
    org.junit.Assume.assumeTrue(
      "grant is pre-set; denial path exercised in the ungranted run",
      !SharedStorage.isGranted(),
    )
    val result = handle("list_files", """{"directory":"device","path":""}""")
    assertTrue(result, result.startsWith("failed"))
    val read = handle("read_file", """{"directory":"device","path":"Download/x.txt"}""")
    assertTrue(read, read.startsWith("failed"))
  }

  @Test
  fun device_list_read_write_with_grant() {
    org.junit.Assume.assumeTrue(
      "all files access not granted; pre-set appops before running",
      SharedStorage.isGranted(),
    )
    val probe = "agent_e2e_probe_${System.currentTimeMillis()}.txt"
    // Create via the app: shell-created files are invisible to the app's FUSE view on the emulator.
    val created =
      handle(
        "write_file",
        """{"directory":"device","path":"Download/$probe","content":"agent-test-marker"}""",
      )
    org.junit.Assume.assumeTrue(
      "device storage not writable; pre-set appops before app start",
      created.startsWith("succeeded"),
    )
    // The shared-storage FUSE view is mounted at process start; when the grant was toggled at
    // runtime the process may still see the sandboxed view. Skip in that case.
    org.junit.Assume.assumeTrue(
      "all files grant not visible to this process; pre-set appops before running",
      File("/storage/emulated/0/Download/$probe").exists(),
    )
    try {
      val listed = handle("list_files", """{"directory":"device","path":"Download"}""")
      assertTrue(listed, listed.contains(probe))

      val read = handle("read_file", """{"directory":"device","path":"Download/$probe"}""")
      assertTrue(read, read.contains("agent-test-marker"))

      val write =
        handle(
          "write_file",
          """{"directory":"device","path":"Download/$probe","content":"rewritten","append":false}""",
        )
      assertTrue(write, write.startsWith("succeeded"))
      val reread = handle("read_file", """{"directory":"device","path":"Download/$probe"}""")
      assertTrue(reread, reread.contains("rewritten"))

      val imported = handle("import_device_file", """{"path":"Download/$probe"}""")
      assertTrue(imported, imported.startsWith("succeeded"))
      assertTrue(imported, imported.contains("imports/"))
    } finally {
      shell("rm -f /storage/emulated/0/Download/$probe")
    }
  }
}