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
import com.google.ai.edge.gallery.tools.OpenAllFilesAccessToolAction
import com.google.ai.edge.gallery.tools.ToolAction
import java.io.File
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Absolute device paths emitted by the model must reach shared storage, not be re-rooted into the
 * sandbox. Grant-dependent tests are gated with Assume: run once ungranted (denial paths) and once
 * with `adb shell appops set com.google.aiedge.gallery MANAGE_EXTERNAL_STORAGE allow` pre-set.
 */
@RunWith(AndroidJUnit4::class)
class DevicePathRoutingInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  private val sandboxRoot: File
    get() = FileSystemHandler.rootDir(context)

  private fun handle(action: String, parameters: String): String =
    runBlocking {
      IntentHandler.handleAction(context, action, parameters, requestPermission = { false })
    }

  private fun shell(command: String): String {
    InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use {
      return java.io.FileInputStream(it.fileDescriptor).readBytes().toString(Charsets.UTF_8)
    }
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
  fun absolute_device_paths_denied_without_grant() {
    assumeTrue("grant pre-set; denial path exercised in the ungranted run", !SharedStorage.isGranted())
    for (path in listOf("/sdcard/Download/x.txt", "/storage/emulated/0/Download/x.txt")) {
      val read = handle("read_file", """{"path":"$path"}""")
      assertTrue(read, read.startsWith("failed"))
      assertTrue(read, read.contains("request_all_files_access"))
      assertTrue(read, read.contains("pick_file"))
    }
  }

  @Test
  fun absolute_device_path_reads_with_grant() {
    assumeTrue("all files access not granted; pre-set appops before running", SharedStorage.isGranted())
    val probe = "agent_abs_probe_${System.currentTimeMillis()}.txt"
    // Create the probe through the app itself: shell-created files are not visible to the app's
    // FUSE view on the emulator, while app-created files are.
    val write =
      handle(
        "write_file",
        """{"directory":"device","path":"Download/$probe","content":"absolute-path-marker"}""",
      )
    assumeTrue("device storage not writable; pre-set appops before app start", write.startsWith("succeeded"))
    assumeTrue(
      "grant not visible to this process; pre-set appops before running",
      File("/storage/emulated/0/Download/$probe").exists(),
    )
    try {
      for (prefix in listOf("/sdcard", "/storage/emulated/0")) {
        val read = handle("read_file", """{"path":"$prefix/Download/$probe"}""")
        assertTrue(read, read.contains("absolute-path-marker"))
      }
    } finally {
      shell("rm -f /storage/emulated/0/Download/$probe")
    }
  }

  @Test
  fun absolute_device_path_lists_with_grant() {
    assumeTrue("all files access not granted; pre-set appops before running", SharedStorage.isGranted())
    val probe = "agent_abs_list_${System.currentTimeMillis()}.txt"
    val write =
      handle("write_file", """{"directory":"device","path":"Download/$probe","content":"x"}""")
    assumeTrue("device storage not writable; pre-set appops before app start", write.startsWith("succeeded"))
    assumeTrue(
      "grant not visible to this process; pre-set appops before running",
      File("/storage/emulated/0/Download/$probe").exists(),
    )
    try {
      val listed = handle("list_files", """{"path":"/storage/emulated/0/Download"}""")
      assertTrue(listed, listed.contains(probe))
    } finally {
      shell("rm -f /storage/emulated/0/Download/$probe")
    }
  }

  @Test
  fun absolute_device_path_writes_with_grant() {
    assumeTrue("all files access not granted; pre-set appops before running", SharedStorage.isGranted())
    val probe = "agent_abs_write_${System.currentTimeMillis()}.txt"
    try {
      val write =
        handle("write_file", """{"path":"/sdcard/Download/$probe","content":"written-via-abs"}""")
      assertTrue(write, write.startsWith("succeeded"))
      assumeTrue(
        "grant not visible to this process; pre-set appops before running",
        File("/storage/emulated/0/Download/$probe").exists(),
      )
      val read = handle("read_file", """{"directory":"device","path":"Download/$probe"}""")
      assertTrue(read, read.contains("written-via-abs"))
    } finally {
      shell("rm -f /storage/emulated/0/Download/$probe")
    }
  }

  @Test
  fun delete_device_path_is_refused() {
    val deleted = handle("delete_file", """{"path":"/sdcard/Download/anything.txt"}""")
    assertTrue(deleted, deleted.startsWith("failed"))
    assertTrue(deleted, deleted.contains("only works inside the agent sandbox"))
  }

  @Test
  fun sandbox_absolute_path_stays_in_sandbox() {
    handle("write_file", """{"path":"abs.txt","content":"sandbox-content"}""")
    val absolute = File(sandboxRoot, "abs.txt").absolutePath
    val read = handle("read_file", """{"path":"$absolute"}""")
    assertEquals("sandbox-content", JSONObject(read).getString("content"))
  }

  @Test
  fun storage_status_reports_roots_and_next_step() {
    val status = JSONObject(handle("storage_status", "{}"))
    assertTrue(status.getString("sandboxRoot").isNotEmpty())
    assertTrue(status.getString("deviceRoot").isNotEmpty())
    assertEquals(SharedStorage.isGranted(), status.getBoolean("deviceAccessGranted"))
    val nextStep = status.getString("nextStep")
    if (SharedStorage.isGranted()) {
      assertTrue(nextStep, nextStep.contains("device"))
    } else {
      assertTrue(nextStep, nextStep.contains("request_all_files_access"))
    }
  }

  @Test
  fun request_all_files_access_without_channel_reports_fallback() {
    val result = handle("request_all_files_access", "{}")
    if (SharedStorage.isGranted()) {
      assertTrue(result, result.startsWith("succeeded"))
      assertTrue(result, result.contains("already granted"))
    } else {
      assertTrue(result, result.startsWith("failed"))
      assertTrue(result, result.contains("no UI channel"))
    }
  }

  @Test
  fun request_all_files_access_sends_ui_action_when_ungranted() {
    assumeTrue("grant pre-set; action path exercised in the ungranted run", !SharedStorage.isGranted())
    val channel = Channel<ToolAction>(Channel.UNLIMITED)
    val result =
      runBlocking {
        IntentHandler.handleAction(
          context,
          "request_all_files_access",
          "{}",
          requestPermission = { false },
          actionChannel = channel,
        )
      }
    assertTrue(result, result.startsWith("succeeded"))
    val action = channel.tryReceive().getOrNull()
    assertTrue("expected OpenAllFilesAccessToolAction, got $action", action is OpenAllFilesAccessToolAction)
    channel.close()
  }

  @Test
  fun file_manager_skill_documents_device_access_flow() {
    val skill =
      context.assets.open("skills/file-manager/SKILL.md").bufferedReader().use { it.readText() }
    assertTrue(skill.contains("storage_status"))
    assertTrue(skill.contains("request_all_files_access"))
    assertTrue(skill.contains("/sdcard"))
    assertTrue(skill.contains("pick_file"))
    assertTrue(skill.contains("choose_save_directory"))
  }
}