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
 * Deterministic, extension-based categorization rules. These resolve the unambiguous binary
 * categories (archives, installers, media) without any model call. Document-like and unknown files
 * are left for the on-device model to refine (e.g. separating personal records from work documents),
 * with [fallback] providing a sensible offline default.
 *
 * Pure functions over file names; exercised directly by unit tests.
 */
object CategorizationRules {
  private val ARCHIVE_EXTENSIONS =
    setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso", "cab", "zst")
  private val INSTALLER_EXTENSIONS =
    setOf("apk", "apks", "xapk", "exe", "msi", "dmg", "deb", "rpm", "appimage", "pkg")
  private val MEDIA_EXTENSIONS =
    setOf(
      "jpg", "jpeg", "png", "gif", "bmp", "webp", "heic", "heif", "svg", "tiff", "ico",
      "mp4", "mkv", "avi", "mov", "webm", "m4v", "3gp", "wmv", "flv",
      "mp3", "wav", "flac", "ogg", "m4a", "aac", "wma", "opus", "mid", "midi",
    )
  private val DOCUMENT_EXTENSIONS =
    setOf(
      "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "rtf", "odt", "ods",
      "odp", "csv", "epub", "djvu", "fb2", "pages", "numbers", "key", "tex",
    )
  private val TEXT_EXTENSIONS =
    setOf("txt", "md", "csv", "log", "json", "xml", "html", "htm", "yaml", "yml", "ini", "cfg", "srt")

  /** Lowercased extension of [name] without the dot, or empty when there is none. */
  fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase()

  /**
   * Returns a definite category for clearly-typed files (archives, installers, media), or null when
   * the file should be offered to the model for a finer decision.
   */
  fun classify(name: String): FileCategory? =
    when (extensionOf(name)) {
      in ARCHIVE_EXTENSIONS -> FileCategory.ARCHIVES
      in INSTALLER_EXTENSIONS -> FileCategory.INSTALLERS
      in MEDIA_EXTENSIONS -> FileCategory.MEDIA
      else -> null
    }

  /** Offline default for files the model did not classify: documents stay documents, rest other. */
  fun fallback(name: String): FileCategory =
    if (extensionOf(name) in DOCUMENT_EXTENSIONS) FileCategory.DOCUMENTS else FileCategory.OTHER

  /** Whether a snippet of [name] can reasonably be read as text to help the model decide. */
  fun isTextLike(name: String): Boolean = extensionOf(name) in TEXT_EXTENSIONS
}