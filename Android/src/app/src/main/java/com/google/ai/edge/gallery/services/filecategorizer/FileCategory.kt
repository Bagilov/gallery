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
 * Destination categories used to organize shared device storage. Each maps to a folder created at
 * the storage root. [OTHER] is the catch-all for files that fit no specific category.
 */
enum class FileCategory(val folderName: String) {
  ARCHIVES("Archives"),
  INSTALLERS("Installers"),
  DOCUMENTS("Documents"),
  MEDIA("Media"),
  PERSONAL("Personal"),
  OTHER("Other");

  companion object {
    /** Resolves a category from a folder name (case-insensitive), or null when unrecognized. */
    fun fromFolderName(name: String): FileCategory? =
      entries.firstOrNull { it.folderName.equals(name.trim(), ignoreCase = true) }
  }
}

/**
 * A file offered for categorization.
 *
 * @property path Path relative to the storage root being organized (e.g. `Download/report.pdf`).
 * @property name File name including extension, used by extension rules and shown to the model.
 * @property sizeBytes File size, shown to the model as a weak signal (e.g. large media).
 */
data class FileCandidate(val path: String, val name: String, val sizeBytes: Long)

/**
 * The prepared categorization: a category for every candidate path. Produced by [FileCategorizer]
 * before any file is moved, so the plan can be reviewed or applied in one batch per category.
 */
data class CategorizationPlan(val assignments: Map<String, FileCategory>) {
  /** Paths assigned to [category], in insertion order. */
  fun pathsFor(category: FileCategory): List<String> =
    assignments.filterValues { it == category }.keys.toList()

  /** Groups all assigned paths by category, omitting categories with no files. */
  fun byCategory(): Map<FileCategory, List<String>> =
    FileCategory.entries.mapNotNull { category ->
      val paths = pathsFor(category)
      if (paths.isEmpty()) null else category to paths
    }.toMap()

  /** Number of files in the plan. */
  val size: Int
    get() = assignments.size
}