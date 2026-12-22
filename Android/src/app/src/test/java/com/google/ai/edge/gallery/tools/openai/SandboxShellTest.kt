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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SandboxShellTest {
  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var root: File
  private lateinit var shell: SandboxShell

  @Before
  fun setUp() {
    root = tempFolder.newFolder("sandbox")
    shell = SandboxShell(root)
  }

  @Test
  fun pwd_starts_at_root() {
    assertEquals("/", shell.execute("pwd"))
  }

  @Test
  fun echo_and_redirection_write_file() {
    shell.execute("echo hello world > out.txt")
    assertEquals("hello world\n", File(root, "out.txt").readText())
    shell.execute("echo more >> out.txt")
    assertEquals("hello world\nmore\n", File(root, "out.txt").readText())
  }

  @Test
  fun cat_reads_file() {
    File(root, "a.txt").writeText("content")
    assertEquals("content", shell.execute("cat a.txt"))
  }

  @Test
  fun ls_lists_entries() {
    File(root, "b.txt").writeText("b")
    File(root, "sub").mkdirs()
    val output = shell.execute("ls")
    assertTrue(output.contains("b.txt"))
    assertTrue(output.contains("sub/"))
  }

  @Test
  fun cd_changes_working_directory_and_persists() {
    File(root, "sub").mkdirs()
    shell.execute("cd sub")
    assertEquals("/sub", shell.execute("pwd"))
    shell.execute("echo inner > note.txt")
    assertTrue(File(root, "sub/note.txt").exists())
  }

  @Test
  fun cd_rejects_escape_out_of_sandbox() {
    val output = shell.execute("cd ../..")
    assertTrue(output, output.startsWith("error"))
    assertEquals("/", shell.execute("pwd"))
  }

  @Test
  fun cat_rejects_path_traversal() {
    val outside = tempFolder.newFile("outside.txt")
    outside.writeText("secret")
    val output = shell.execute("cat ../outside.txt")
    assertTrue(output, output.startsWith("error"))
  }

  @Test
  fun cp_and_mv_move_files() {
    File(root, "src.txt").writeText("data")
    shell.execute("cp src.txt copy.txt")
    assertEquals("data", File(root, "copy.txt").readText())
    shell.execute("mv copy.txt moved.txt")
    assertFalse(File(root, "copy.txt").exists())
    assertEquals("data", File(root, "moved.txt").readText())
  }

  @Test
  fun rm_deletes_file_and_requires_r_for_directories() {
    File(root, "gone.txt").writeText("x")
    shell.execute("rm gone.txt")
    assertFalse(File(root, "gone.txt").exists())

    File(root, "dir").mkdirs()
    val withoutR = shell.execute("rm dir")
    assertTrue(withoutR, withoutR.startsWith("error"))
    shell.execute("rm -r dir")
    assertFalse(File(root, "dir").exists())
  }

  @Test
  fun rm_refuses_sandbox_root() {
    for (path in listOf(".", "/", "sub/..")) {
      File(root, "sub").mkdirs()
      val output = shell.execute("rm -r $path")
      assertTrue(output, output.startsWith("error"))
      assertTrue("root must survive: $path", root.exists())
    }
  }

  @Test
  fun grep_finds_matching_lines() {
    File(root, "log.txt").writeText("alpha\nBeta\nbeta two\n")
    val output = shell.execute("grep -i -n beta log.txt")
    assertTrue(output.contains("2:Beta"))
    assertTrue(output.contains("3:beta two"))
    assertFalse(output.contains("alpha"))
    val caseSensitive = shell.execute("grep beta log.txt")
    assertFalse(caseSensitive.contains("Beta"))
  }

  @Test
  fun head_and_tail_slice_lines() {
    File(root, "lines.txt").writeText((1..20).joinToString("\n") { "line$it" })
    assertEquals("line1\nline2\n", shell.execute("head -n 2 lines.txt"))
    assertEquals("line19\nline20\n", shell.execute("tail -n 2 lines.txt"))
  }

  @Test
  fun find_matches_glob() {
    File(root, "notes").mkdirs()
    File(root, "notes/a.md").writeText("a")
    File(root, "notes/b.txt").writeText("b")
    val output = shell.execute("find . -name *.md")
    assertTrue(output.contains("notes/a.md"))
    assertFalse(output.contains("b.txt"))
  }

  @Test
  fun wc_counts_lines_words_chars() {
    File(root, "w.txt").writeText("one two\nthree\n")
    val output = shell.execute("wc w.txt")
    assertTrue(output, output.startsWith("2 3 14"))
  }

  @Test
  fun unknown_command_reports_error() {
    assertTrue(shell.execute("frobnicate").startsWith("error"))
  }

  @Test
  fun tokenize_honors_quotes() {
    assertEquals(
      listOf("echo", "hello world", "a b"),
      SandboxShell.tokenize("echo 'hello world' \"a b\""),
    )
  }

  @Test
  fun glob_to_regex_matches_star_and_question() {
    val regex = SandboxShell.globToRegex("*.txt")
    assertTrue(regex.matches("notes.txt"))
    assertFalse(regex.matches("notes.md"))
    assertTrue(SandboxShell.globToRegex("file?.dat").matches("file1.dat"))
  }

  @Test
  fun redirect_caps_written_output() {
    val big = "x".repeat(250_000)
    shell.execute("echo $big > big.txt")
    val written = File(root, "big.txt").length()
    assertTrue("written file must be capped, got $written", written <= 100_000)
  }

  @Test
  fun quoted_absolute_path_with_leading_space_resolves_from_root() {
    assertEquals("", shell.execute("echo hi > /note.txt"))
    assertEquals("hi\n", shell.execute("cat ' /note.txt'"))
  }
}
