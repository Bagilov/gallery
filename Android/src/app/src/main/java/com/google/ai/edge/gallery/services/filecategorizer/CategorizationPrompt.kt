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

import com.squareup.moshi.Moshi
import com.squareup.moshi.Types

/**
 * Builds the batch prompt sent to the on-device model and parses its JSON reply. Keeping prompt
 * construction and parsing pure (no Android or model dependency) lets both be unit-tested with
 * fixtures, and lets many files be classified in a single inference call.
 */
object CategorizationPrompt {
  private const val MAX_SNIPPET_CHARS = 200

  private val MOSHI: Moshi = Moshi.Builder().build()
  private val MAP_TYPE = Types.newParameterizedType(Map::class.java, String::class.java, String::class.java)
  private val MAP_ADAPTER = MOSHI.adapter<Map<String, String>>(MAP_TYPE)

  /**
   * Builds a prompt asking the model to assign each candidate to one category folder. [snippets]
   * maps a candidate path to a short text excerpt (from opening the file) used to disambiguate
   * document-like files; entries may be blank.
   */
  fun build(candidates: List<FileCandidate>, snippets: Map<String, String> = emptyMap()): String {
    val builder = StringBuilder()
    builder.append(
      "You are a file organizer. Assign each file below to exactly one category folder:\n" +
        "- Archives: compressed bundles and disk images.\n" +
        "- Installers: apps and setup packages.\n" +
        "- Documents: work, study, and reference documents.\n" +
        "- Media: photos, video, and audio.\n" +
        "- Personal: identity papers, contracts, medical, financial, and other private records.\n" +
        "- Other: anything that fits none of the above.\n" +
        "Reply with ONLY a JSON object mapping each file path to its folder name. No prose, no " +
        "markdown.\n\nFiles:\n"
    )
    for (candidate in candidates) {
      builder.append("- path=\"").append(candidate.path).append("\" name=\"")
        .append(candidate.name).append("\" size=").append(candidate.sizeBytes)
      val snippet = snippets[candidate.path]?.trim().orEmpty()
      if (snippet.isNotEmpty()) {
        builder.append(" snippet=\"").append(snippet.take(MAX_SNIPPET_CHARS).replace('\n', ' '))
          .append('"')
      }
      builder.append('\n')
    }
    return builder.toString()
  }

  /**
   * Parses the model's reply into path → category. Tolerates surrounding prose and markdown code
   * fences by extracting the outermost JSON object; unknown folder names and malformed replies
   * yield an empty or partial map rather than throwing.
   */
  fun parse(raw: String): Map<String, FileCategory> {
    val start = raw.indexOf('{')
    val end = raw.lastIndexOf('}')
    if (start < 0 || end <= start) return emptyMap()
    val json = raw.substring(start, end + 1)
    val parsed =
      try {
        MAP_ADAPTER.fromJson(json) ?: return emptyMap()
      } catch (e: Exception) {
        return emptyMap()
      }
    val result = mutableMapOf<String, FileCategory>()
    for ((path, folder) in parsed) {
      val category = FileCategory.fromFolderName(folder)
      if (category != null) result[path] = category
    }
    return result
  }
}