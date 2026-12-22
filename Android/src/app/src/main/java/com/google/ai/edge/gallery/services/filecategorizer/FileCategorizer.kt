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

/**
 * Produces a [CategorizationPlan] for a list of files without moving anything. Unambiguous files are
 * resolved by [CategorizationRules]; the rest are offered to an on-device model in batches via
 * [FileClassifier], optionally enriched with a short content excerpt from [ContentInspector] so the
 * model can "open and look inside" text-like files. With no classifier the engine still produces a
 * sensible rules-only plan, so categorization never hard-depends on a loaded model.
 */
class FileCategorizer(
  private val classifier: FileClassifier?,
  private val inspector: ContentInspector? = null,
  batchSize: Int = 40,
) {
  private val effectiveBatchSize = batchSize.coerceAtLeast(1)

  /** Assigns a category to every candidate, preferring rules, then the model, then a fallback. */
  suspend fun categorize(candidates: List<FileCandidate>): CategorizationPlan {
    val assignments = LinkedHashMap<String, FileCategory>()
    val unresolved = mutableListOf<FileCandidate>()
    for (candidate in candidates) {
      val rule = CategorizationRules.classify(candidate.name)
      if (rule != null) assignments[candidate.path] = rule else unresolved += candidate
    }
    if (classifier == null) {
      for (candidate in unresolved) {
        assignments[candidate.path] = CategorizationRules.fallback(candidate.name)
      }
      return CategorizationPlan(assignments)
    }
    for (batch in unresolved.chunked(effectiveBatchSize)) {
      val snippets = readSnippets(batch)
      val prompt = CategorizationPrompt.build(batch, snippets)
      val parsed =
        try {
          CategorizationPrompt.parse(classifier.complete(prompt))
        } catch (e: Exception) {
          emptyMap()
        }
      for (candidate in batch) {
        assignments[candidate.path] = parsed[candidate.path] ?: CategorizationRules.fallback(candidate.name)
      }
    }
    return CategorizationPlan(assignments)
  }

  private fun readSnippets(batch: List<FileCandidate>): Map<String, String> {
    val reader = inspector ?: return emptyMap()
    val snippets = mutableMapOf<String, String>()
    for (candidate in batch) {
      if (!CategorizationRules.isTextLike(candidate.name)) continue
      val snippet =
        try {
          reader.snippet(candidate.path)
        } catch (e: Exception) {
          null
        }
      if (!snippet.isNullOrBlank()) snippets[candidate.path] = snippet
    }
    return snippets
  }
}

/** Runs one inference pass over a batch [prompt] and returns the model's raw text reply. */
fun interface FileClassifier {
  suspend fun complete(prompt: String): String
}

/** Reads a short text excerpt of the file at [path] to help categorization, or null if unreadable. */
fun interface ContentInspector {
  fun snippet(path: String): String?
}