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

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * Access to the shared ("user") filesystem, gated by the user-granted "All files access"
 * permission ([Environment.isExternalStorageManager]). Exposed to the agent as the special
 * directory name `device` in file intents. Without the grant, only the sandbox and explicitly
 * granted SAF directories are reachable.
 */
object SharedStorage {
  /** Directory name used by file intents to address the shared storage root. */
  const val DEVICE_DIRECTORY = "device"

  private const val MAX_READ_BYTES = 1_000_000L

  fun isGranted(): Boolean = Environment.isExternalStorageManager()

  fun root(): File = Environment.getExternalStorageDirectory()

  /** Resolves a shared-storage-relative path, confined to the shared root. */
  fun resolve(path: String): File = resolveWithinSharedRoot(root(), path)

  /** Pure path resolution used by [resolve]; also exercised directly by unit tests. */
  internal fun resolveWithinSharedRoot(root: File, path: String): File {
    val cleaned = path.trim().trimStart('/')
    val canonicalRoot = root.canonicalFile
    val target = if (cleaned.isEmpty()) canonicalRoot else File(canonicalRoot, cleaned).canonicalFile
    if (target != canonicalRoot && !target.path.startsWith(canonicalRoot.path + File.separator)) {
      throw SecurityException("Path escapes the shared storage root: $path")
    }
    return target
  }

  /** Lists a shared-storage directory as [FileEntryDto]s (paths relative to the shared root). */
  fun list(path: String): List<FileEntryDto> {
    val root = root().canonicalFile
    val target = resolve(path)
    if (!target.exists()) throw IllegalArgumentException("path does not exist: $path")
    if (!target.isDirectory) throw IllegalArgumentException("not a directory: $path")
    return (target.listFiles() ?: emptyArray())
      .filter { !it.name.startsWith(".") }
      .sortedBy { it.name.lowercase() }
      .map { entry ->
        FileEntryDto(
          name = entry.name,
          path = entry.relativeTo(root).path,
          isDirectory = entry.isDirectory,
          sizeBytes = if (entry.isFile) entry.length() else 0L,
        )
      }
  }

  /** Reads a UTF-8 text file from shared storage (max 1 MB). */
  fun read(path: String): String {
    val target = resolve(path)
    if (!target.exists()) throw IllegalArgumentException("file does not exist: $path")
    if (!target.isFile) throw IllegalArgumentException("not a file: $path")
    if (target.length() > MAX_READ_BYTES) {
      throw IllegalArgumentException("file too large to read (${target.length()} bytes)")
    }
    return target.readText()
  }

  /** Writes UTF-8 text into shared storage, creating parent directories as needed. */
  fun write(path: String, content: String, append: Boolean): String {
    val cleaned = path.trim().trimStart('/')
    if (cleaned.isEmpty()) throw IllegalArgumentException("empty file name")
    val target = resolve(cleaned)
    if (target.isDirectory) throw IllegalArgumentException("path is a directory: $cleaned")
    target.parentFile?.mkdirs()
    if (append && target.exists()) target.appendText(content) else target.writeText(content)
    return cleaned
  }

  /** Copies a shared-storage file into the agent sandbox; returns the sandbox-relative path. */
  fun importToSandbox(context: Context, path: String): String {
    val source = resolve(path)
    if (!source.isFile) throw IllegalArgumentException("not a file: $path")
    val importsDir = File(FileSystemHandler.rootDir(context), "imports").apply { mkdirs() }
    val existing = importsDir.listFiles()?.map { it.name }?.toSet() ?: emptySet()
    val target = File(importsDir, SafFileOperations.uniqueName(existing, source.name))
    source.copyTo(target, overwrite = false)
    return "imports/${target.name}"
  }
}