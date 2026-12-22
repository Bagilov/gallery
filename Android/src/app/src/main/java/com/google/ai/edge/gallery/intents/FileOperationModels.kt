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

import com.squareup.moshi.JsonClass
import java.io.File

/**
 * Parameters for the read/write/delete/list file intents.
 *
 * @property path Path relative to the agent file sandbox root (or to [directory] when set). An
 *   empty string refers to the root itself. Absolute device paths (`/sdcard/…`,
 *   `/storage/emulated/0/…`) are routed to shared storage by [FilePathRouting].
 * @property content Text content to persist for a write. Ignored by read/delete/list.
 * @property append Whether a write appends to an existing file instead of replacing it.
 * @property directory Optional name of a user-granted save directory, or `device` for shared
 *   storage. When set, read/write/list operate inside that area instead of the sandbox.
 * @property fileName Optional target file name used by `export_file`.
 * @property destination Target path used by `move_file`; resolved in the same area as [path]. For
 *   `move_files` it is the destination directory that receives every entry of [paths].
 * @property paths Source paths moved together by `move_files` into [destination]; each keeps its
 *   own file name. All paths must resolve to the same storage area as [destination].
 */
@JsonClass(generateAdapter = true)
data class FileOperationParams(
  val path: String = "",
  val content: String? = null,
  val append: Boolean = false,
  val directory: String? = null,
  val fileName: String? = null,
  val destination: String? = null,
  val paths: List<String>? = null,
)

/** A single entry returned by [FileSystemHandler.listFiles]. */
@JsonClass(generateAdapter = true)
data class FileEntryDto(
  val name: String,
  val path: String,
  val isDirectory: Boolean,
  val sizeBytes: Long,
)

/** JSON payload returned by [FileSystemHandler.listFiles]. */
@JsonClass(generateAdapter = true) data class ListFilesResponse(val files: List<FileEntryDto>)

/** JSON payload returned by [FileSystemHandler.readFile]. */
@JsonClass(generateAdapter = true) data class ReadFileResponse(val path: String, val content: String)

/**
 * Resolves [relativePath] under [root] and rejects any result that escapes [root].
 *
 * The comparison uses canonical paths, so `..` segments and symlinks cannot be used to break out of
 * the sandbox. An empty [relativePath] resolves to [root] itself.
 *
 * @throws SecurityException if the resolved path is not [root] or a descendant of it.
 */
internal fun resolveWithinRoot(root: File, relativePath: String): File {
  val cleaned = relativePath.trim().trimStart('/', '\\')
  val candidate = if (cleaned.isEmpty()) root else File(root, cleaned)
  val canonicalRoot = root.canonicalFile
  val canonicalCandidate = candidate.canonicalFile
  val insideRoot =
    canonicalCandidate == canonicalRoot ||
      canonicalCandidate.path.startsWith(canonicalRoot.path + File.separator)
  if (!insideRoot) {
    throw SecurityException("Path escapes the sandbox: $relativePath")
  }
  return canonicalCandidate
}

/**
 * Creates a directory (with any missing parents) under [root] and returns its root-relative path.
 *
 * Pure path logic shared by the sandbox and device-storage `mkdir` intents; exercised directly by
 * unit tests with a temporary root. An existing directory is a no-op success; an existing file at
 * the same path is an error.
 *
 * @throws SecurityException if the resolved path escapes [root].
 * @throws IllegalArgumentException if the path is empty or already occupied by a file.
 */
internal fun makeDirectoryWithinRoot(root: File, path: String): String {
  val cleaned = path.trim().trimStart('/', '\\')
  if (cleaned.isEmpty()) throw IllegalArgumentException("empty directory name")
  val target = resolveWithinRoot(root, cleaned)
  if (target.exists() && !target.isDirectory) {
    throw IllegalArgumentException("path is a file: $cleaned")
  }
  if (!target.mkdirs() && !target.isDirectory) {
    throw IllegalArgumentException("could not create directory: $cleaned")
  }
  return target.relativeTo(root.canonicalFile).path
}

/**
 * Moves a file or directory from [source] to [destination] within [root], returning the
 * destination's root-relative path. Never overwrites an existing destination and never deletes
 * data: a same-filesystem rename is preferred, with a copy-then-remove fallback across filesystems.
 *
 * Pure path logic shared by the sandbox and device-storage `move_file` intents; exercised directly
 * by unit tests with a temporary root.
 *
 * @throws SecurityException if a path escapes [root] or [source] is the root itself.
 * @throws IllegalArgumentException if the source is missing, the destination exists, or the
 *   destination lies inside the source directory.
 */
internal fun moveFileWithinRoot(root: File, source: String, destination: String): String {
  val canonicalRoot = root.canonicalFile
  val src = resolveWithinRoot(root, source)
  val dst = resolveWithinRoot(root, destination)
  if (src == canonicalRoot) throw SecurityException("refusing to move the storage root")
  if (!src.exists()) throw IllegalArgumentException("source does not exist: $source")
  if (dst.exists()) throw IllegalArgumentException("destination already exists: $destination")
  if (dst.path.startsWith(src.path + File.separator)) {
    throw IllegalArgumentException("cannot move a directory into itself: $destination")
  }
  dst.parentFile?.mkdirs()
  if (!src.renameTo(dst)) {
    if (src.isDirectory) src.copyRecursively(dst, overwrite = false) else src.copyTo(dst, overwrite = false)
    if (!src.deleteRecursively()) {
      throw IllegalStateException("could not remove source after copy: $source")
    }
  }
  return dst.relativeTo(canonicalRoot).path
}

/** One source that could not be moved by [moveBatchWithinRoot], with a human-readable reason. */
data class BatchMoveFailure(val source: String, val reason: String)

/**
 * Outcome of a batch move: root-relative destination paths that were moved, per-source failures,
 * and sources skipped because an entry of the same name already exists at the destination. Skips
 * are a safe no-op (nothing is overwritten), distinct from real errors. A failing entry never aborts
 * the rest of the batch.
 */
data class BatchMoveResult(
  val moved: List<String>,
  val failures: List<BatchMoveFailure>,
  val skipped: List<String> = emptyList(),
)

/**
 * Moves every entry of [sources] into the directory [destinationDir] under [root], keeping each
 * source's file name. The destination directory is created if missing. Each move reuses
 * [moveFileWithinRoot], so nothing is overwritten or deleted. A source whose name already exists at
 * the destination is recorded in [BatchMoveResult.skipped] (a safe no-op), while a genuinely bad
 * source (missing, escaping, or a directory moved into itself) is recorded as a failure; either way
 * the rest of the batch still proceeds. This collapses many single-file moves into one call so an
 * agent does not pay a model round-trip per file.
 *
 * @throws IllegalArgumentException if [destinationDir] is empty, is a file, or cannot be created.
 * @throws SecurityException if [destinationDir] escapes [root].
 */
internal fun moveBatchWithinRoot(
  root: File,
  sources: List<String>,
  destinationDir: String,
): BatchMoveResult {
  val cleanedDir = destinationDir.trim().trimStart('/', '\\')
  if (cleanedDir.isEmpty()) throw IllegalArgumentException("empty destination directory")
  val dir = resolveWithinRoot(root, cleanedDir)
  if (dir.exists() && !dir.isDirectory) {
    throw IllegalArgumentException("destination is a file: $cleanedDir")
  }
  if (!dir.mkdirs() && !dir.isDirectory) {
    throw IllegalArgumentException("could not create destination directory: $cleanedDir")
  }
  val canonicalRoot = root.canonicalFile
  val moved = mutableListOf<String>()
  val failures = mutableListOf<BatchMoveFailure>()
  val skipped = mutableListOf<String>()
  for (source in sources) {
    try {
      val src = resolveWithinRoot(root, source)
      val target = File(dir, src.name)
      if (target.exists()) {
        skipped += source
        continue
      }
      moved += moveFileWithinRoot(root, source, target.relativeTo(canonicalRoot).path)
    } catch (e: Exception) {
      failures += BatchMoveFailure(source, e.message ?: e.javaClass.simpleName)
    }
  }
  return BatchMoveResult(moved, failures, skipped)
}