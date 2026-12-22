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

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.gallery.intents.FileSystemHandler
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Functional smoke check of the agent tool categories the user asked about: create, read, edit,
 * search (local_shell + file_search), web_search and an internet download. File categories run
 * against the real on-device sandbox and are deterministic; web_search and download hit live
 * endpoints, so they verify reachability rather than fixed content. Scratch verification only.
 */
@RunWith(AndroidJUnit4::class)
class ToolsSmokeInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val root: File get() = FileSystemHandler.rootDir(context)
  private val shell: SandboxShell get() = SandboxShell(root)

  private fun unique(name: String): String = "${name}_${System.nanoTime()}.txt"

  @Test
  fun create_localShellWritesFile() {
    val f = unique("create")
    shell.execute("echo hello tools > $f")
    assertTrue("created file must exist", File(root, f).isFile)
    assertTrue("ls must list it", shell.execute("ls").contains(f))
    File(root, f).delete()
  }

  @Test
  fun read_localShellCatsContent() {
    val f = unique("read")
    File(root, f).writeText("readable content\n")
    assertTrue("cat must return content", shell.execute("cat $f").contains("readable content"))
    File(root, f).delete()
  }

  @Test
  fun edit_localShellAppendCopyMove() {
    val f = unique("edit")
    val copy = unique("editcopy")
    val moved = unique("editmoved")
    shell.execute("echo first > $f")
    shell.execute("echo second >> $f")
    assertTrue("append must add line", shell.execute("cat $f").contains("second"))
    shell.execute("cp $f $copy")
    shell.execute("mv $copy $moved")
    assertTrue("mv must leave moved file", File(root, moved).isFile)
    assertTrue("cp source must be gone after mv", !File(root, copy).exists())
    File(root, f).delete()
    File(root, moved).delete()
  }

  @Test
  fun search_localShellGrepAndFind() {
    val f = unique("search")
    File(root, f).writeText("alpha\nneedle_marker\nbeta\n")
    assertTrue("grep must match", shell.execute("grep needle_marker $f").contains("needle_marker"))
    assertTrue("find must locate", shell.execute("find . -name $f").contains(f))
    File(root, f).delete()
  }

  @Test
  fun search_fileSearchToolFindsMarker() {
    val f = unique("filesearch")
    val marker = "marker_${System.nanoTime()}"
    File(root, f).writeText("line one\n$marker\nline three\n")
    val hits = SandboxFileSearch.searchDevice(context, null, marker, "", 10)
    assertTrue("file_search must find the marker", hits.any { it.path.contains(f) })
    File(root, f).delete()
  }

  @Test
  fun webSearch_liveReturnsResults() {
    val results = WebSearchClient.search("capital of Australia", 3)
    assertTrue("web_search must return at least one result", results.isNotEmpty())
  }

  @Test
  fun download_liveFetchesUrlIntoSandbox() {
    val connection = URL("https://example.com/").openConnection() as HttpURLConnection
    connection.connectTimeout = 10_000
    connection.readTimeout = 15_000
    connection.setRequestProperty("User-Agent", "EdgeGallery/1.0 (tools smoke check)")
    val bytes =
      try {
        assertTrue("HTTP 200 expected", connection.responseCode == HttpURLConnection.HTTP_OK)
        connection.inputStream.use { it.readBytes() }
      } finally {
        connection.disconnect()
      }
    val target = File(root, unique("download"))
    target.writeBytes(bytes)
    assertTrue("downloaded file must be non-empty", target.length() > 0)
    target.delete()
  }
}
