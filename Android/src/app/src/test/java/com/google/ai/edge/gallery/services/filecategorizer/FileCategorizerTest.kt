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

package com.google.ai.edge.gallery.services.filecategorizer

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the categorization orchestrator using a fake classifier and inspector, so no real
 * model or filesystem is needed. Covers rules-first resolution, model refinement, batching,
 * content inspection, and graceful fallbacks.
 */
class FileCategorizerTest {
  private class RecordingClassifier(private val reply: String) : FileClassifier {
    val prompts = mutableListOf<String>()

    override suspend fun complete(prompt: String): String {
      prompts += prompt
      return reply
    }
  }

  private fun candidate(name: String) = FileCandidate("Download/$name", name, 100)

  @Test
  fun rules_resolve_binary_categories_without_calling_model() = runBlocking {
    val classifier = RecordingClassifier("{}")
    val plan =
      FileCategorizer(classifier)
        .categorize(listOf(candidate("a.zip"), candidate("b.apk"), candidate("c.jpg")))
    assertEquals(FileCategory.ARCHIVES, plan.assignments["Download/a.zip"])
    assertEquals(FileCategory.INSTALLERS, plan.assignments["Download/b.apk"])
    assertEquals(FileCategory.MEDIA, plan.assignments["Download/c.jpg"])
    assertTrue(classifier.prompts.isEmpty())
  }

  @Test
  fun model_refines_ambiguous_documents() = runBlocking {
    val classifier =
      RecordingClassifier("""{"Download/passport.pdf":"Personal","Download/report.pdf":"Documents"}""")
    val plan =
      FileCategorizer(classifier)
        .categorize(listOf(candidate("passport.pdf"), candidate("report.pdf")))
    assertEquals(FileCategory.PERSONAL, plan.assignments["Download/passport.pdf"])
    assertEquals(FileCategory.DOCUMENTS, plan.assignments["Download/report.pdf"])
    assertEquals(1, classifier.prompts.size)
  }

  @Test
  fun falls_back_when_model_omits_a_path() = runBlocking {
    val classifier = RecordingClassifier("""{"Download/passport.pdf":"Personal"}""")
    val plan =
      FileCategorizer(classifier)
        .categorize(listOf(candidate("passport.pdf"), candidate("report.pdf")))
    assertEquals(FileCategory.PERSONAL, plan.assignments["Download/passport.pdf"])
    assertEquals(FileCategory.DOCUMENTS, plan.assignments["Download/report.pdf"])
  }

  @Test
  fun rules_only_mode_when_no_classifier() = runBlocking {
    val plan =
      FileCategorizer(classifier = null)
        .categorize(listOf(candidate("a.zip"), candidate("report.pdf"), candidate("x.bin")))
    assertEquals(FileCategory.ARCHIVES, plan.assignments["Download/a.zip"])
    assertEquals(FileCategory.DOCUMENTS, plan.assignments["Download/report.pdf"])
    assertEquals(FileCategory.OTHER, plan.assignments["Download/x.bin"])
  }

  @Test
  fun batches_large_unresolved_lists() = runBlocking {
    val classifier = RecordingClassifier("{}")
    val candidates = (1..95).map { candidate("doc$it.pdf") }
    val plan = FileCategorizer(classifier, batchSize = 40).categorize(candidates)
    assertEquals(3, classifier.prompts.size)
    assertEquals(95, plan.size)
    assertTrue(plan.assignments.values.all { it == FileCategory.DOCUMENTS })
  }

  @Test
  fun inspector_snippet_is_sent_for_text_files() = runBlocking {
    val classifier = RecordingClassifier("""{"Download/notes.txt":"Documents"}""")
    val inspector = ContentInspector { path -> if (path.endsWith("notes.txt")) "budget draft" else null }
    FileCategorizer(classifier, inspector).categorize(listOf(candidate("notes.txt")))
    assertTrue(classifier.prompts.single().contains("budget draft"))
  }

  @Test
  fun inspector_failure_is_tolerated() = runBlocking {
    val classifier = RecordingClassifier("{}")
    val inspector = ContentInspector { throw IllegalStateException("unreadable") }
    val plan = FileCategorizer(classifier, inspector).categorize(listOf(candidate("notes.txt")))
    assertEquals(FileCategory.DOCUMENTS, plan.assignments["Download/notes.txt"])
  }

  @Test
  fun model_failure_falls_back_to_rules() = runBlocking {
    val classifier = FileClassifier { throw IllegalStateException("model crashed") }
    val plan = FileCategorizer(classifier).categorize(listOf(candidate("report.pdf")))
    assertEquals(FileCategory.DOCUMENTS, plan.assignments["Download/report.pdf"])
  }

  @Test
  fun byCategory_groups_paths_and_omits_empty_categories() = runBlocking {
    val classifier = RecordingClassifier("{}")
    val plan =
      FileCategorizer(classifier)
        .categorize(listOf(candidate("a.zip"), candidate("b.zip"), candidate("report.pdf")))
    val grouped = plan.byCategory()
    assertEquals(listOf("Download/a.zip", "Download/b.zip"), grouped[FileCategory.ARCHIVES])
    assertEquals(listOf("Download/report.pdf"), grouped[FileCategory.DOCUMENTS])
    assertTrue(FileCategory.MEDIA !in grouped)
  }
}