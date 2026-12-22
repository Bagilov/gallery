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

package com.google.ai.edge.gallery.services.vectorsearch

import java.io.File
import java.security.MessageDigest

/** Cheap change-detection signature for a file. */
data class FileFingerprint(val modifiedAt: Long, val sizeBytes: Long, val contentHash: String)

/**
 * Discovers indexable text files under a set of roots and computes their fingerprints.
 *
 * Only known text extensions within a size budget are considered; hidden files and directories are
 * skipped. The scanner is filesystem-only (no Android dependencies) so it is unit-testable.
 */
object FileScanner {
  val TEXT_EXTENSIONS =
    setOf(
      "txt", "md", "markdown", "rst", "org", "json", "csv", "tsv", "log", "yaml", "yml",
      "xml", "html", "htm", "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "c", "h",
      "cpp", "hpp", "cc", "go", "rs", "rb", "sh", "sql", "tex", "toml", "ini", "cfg",
    )

  const val MAX_FILE_BYTES = 2_000_000L
  const val DEFAULT_MAX_FILES = 5_000

  /** Returns up to [maxFiles] indexable files beneath [roots], skipping hidden entries. */
  fun scan(roots: List<File>, maxFiles: Int = DEFAULT_MAX_FILES): List<File> {
    val result = ArrayList<File>()
    val seen = HashSet<String>()
    for (root in roots) {
      if (!root.isDirectory) continue
      root.walkTopDown()
        .onEnter { dir -> !dir.name.startsWith(".") }
        .filter { it.isFile && !it.name.startsWith(".") && isIndexable(it) }
        .forEach { file ->
          if (result.size >= maxFiles) return@forEach
          if (seen.add(file.absolutePath)) result.add(file)
        }
      if (result.size >= maxFiles) break
    }
    return result
  }

  /** True when [file] has a known text extension and is within the size budget. */
  fun isIndexable(file: File): Boolean {
    val ext = file.extension.lowercase()
    return ext in TEXT_EXTENSIONS && file.length() in 1..MAX_FILE_BYTES
  }

  /** Reads up to [MAX_FILE_BYTES] of [file] and returns its fingerprint, or null on read failure. */
  fun fingerprint(file: File): FileFingerprint? =
    try {
      val bytes = file.inputStream().use { it.readNBytes(MAX_FILE_BYTES.toInt()) }
      val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
      FileFingerprint(file.lastModified(), file.length(), hash)
    } catch (e: Exception) {
      null
    }

  /** Reads the indexable text of [file], or null when unreadable. */
  fun readText(file: File): String? =
    try {
      file.inputStream().use { String(it.readNBytes(MAX_FILE_BYTES.toInt()), Charsets.UTF_8) }
    } catch (e: Exception) {
      null
    }
}
