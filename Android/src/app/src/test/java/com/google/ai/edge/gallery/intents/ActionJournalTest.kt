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

class ActionJournalTest {
  @get:Rule val tempFolder = TemporaryFolder()

  private fun journalFile(): File = File(tempFolder.root, "journal.tsv")

  @Test
  fun append_and_read_roundtrip_preserves_fields() {
    val file = journalFile()
    ActionJournal.append(file, action = "set_volume", parameters = "{\"percent\":10}", result = "succeeded", nowMs = 1000L)
    val entries = ActionJournal.read(file)
    assertEquals(1, entries.size)
    assertEquals(1000L, entries[0].timeMs)
    assertEquals("set_volume", entries[0].action)
    assertEquals("{\"percent\":10}", entries[0].parameters)
    assertEquals("succeeded", entries[0].result)
  }

  @Test
  fun append_keeps_only_newest_entries() {
    val file = journalFile()
    for (i in 1..5) {
      ActionJournal.append(file, action = "a$i", parameters = "p$i", result = "r$i", maxEntries = 2, nowMs = i.toLong())
    }
    val entries = ActionJournal.read(file)
    assertEquals(2, entries.size)
    assertEquals(listOf("a4", "a5"), entries.map { it.action })
  }

  @Test
  fun append_clips_long_parameters_and_collapses_whitespace() {
    val file = journalFile()
    val longParams = "x".repeat(500) + "\n  y"
    ActionJournal.append(file, action = "read_file", parameters = longParams, result = "ok")
    val saved = ActionJournal.read(file).single()
    assertTrue(saved.parameters.length <= 301)
    assertTrue(saved.parameters.endsWith("…"))
    assertTrue(!saved.parameters.contains("\n"))
  }

  @Test
  fun read_skips_corrupt_lines() {
    val file = journalFile()
    ActionJournal.append(file, action = "a", parameters = "p", result = "r", nowMs = 1L)
    file.appendText("\nnot\ta\tvalid\tline\textra\nbroken")
    assertEquals(1, ActionJournal.read(file).size)
  }

  @Test
  fun read_missing_file_returns_empty_list() {
    assertTrue(ActionJournal.read(File(tempFolder.root, "missing.tsv")).isEmpty())
  }

  @Test
  fun correlation_is_extracted_and_roundtripped() {
    val file = journalFile()
    ActionJournal.append(
      file,
      action = "run_applet",
      parameters = "{}",
      result = "succeeded: ran headlessly [job c2d4b7b5]",
      correlationId = "job:c2d4b7b5",
      nowMs = 5L,
    )
    val saved = ActionJournal.read(file).single()
    assertEquals("job:c2d4b7b5", saved.correlationId)
  }

  @Test
  fun legacy_four_column_lines_still_parse() {
    val file = journalFile()
    ActionJournal.append(file, action = "a", parameters = "p", result = "r", nowMs = 1L)
    assertEquals("", ActionJournal.read(file).single().correlationId)
  }
}
