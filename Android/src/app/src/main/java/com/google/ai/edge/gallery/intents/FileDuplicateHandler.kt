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
import android.util.Log
import com.google.ai.edge.gallery.data.DataStoreRepository
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Parameters for the `find_duplicates` intent.
 *
 * @property path Directory to scan, relative to the storage root (empty = the whole root).
 * @property directory `device` for shared storage, or omitted for the agent sandbox.
 */
@JsonClass(generateAdapter = true)
data class FindDuplicatesParams(val path: String = "", val directory: String? = null)

/** A set of files with byte-identical content, identified by size and SHA-256. */
@JsonClass(generateAdapter = true)
data class DuplicateGroupDto(val sizeBytes: Long, val hash: String, val paths: List<String>)

/** JSON payload returned by [FileDuplicateHandler.findDuplicates]. */
@JsonClass(generateAdapter = true)
data class FindDuplicatesResponse(val groups: List<DuplicateGroupDto>, val scanned: Int)

/** Largest file hashed for duplicate detection, so a whole-device scan stays bounded. */
internal const val DUP_MAX_HASH_BYTES = 50_000_000L

/**
 * Finds groups of byte-identical files under [root]. Pure logic exercised directly by unit tests with
 * a temporary root. Files are first grouped by size (cheap); only sizes shared by two or more files
 * are hashed, so unique files never pay for a digest. Empty files and hidden files are ignored.
 *
 * @throws IllegalArgumentException if [scopePath] is missing or not a directory.
 * @throws SecurityException if [scopePath] escapes [root].
 */
internal fun findDuplicatesWithinRoot(root: File, scopePath: String): List<DuplicateGroupDto> {
  val scope = resolveWithinRoot(root, scopePath)
  if (!scope.exists()) throw IllegalArgumentException("path does not exist: $scopePath")
  if (!scope.isDirectory) throw IllegalArgumentException("not a directory: $scopePath")
  val canonicalRoot = root.canonicalFile
  val bySize = mutableMapOf<Long, MutableList<File>>()
  for (file in scope.walkTopDown()) {
    if (!file.isFile || file.name.startsWith(".")) continue
    val size = file.length()
    if (size == 0L || size > DUP_MAX_HASH_BYTES) continue
    bySize.getOrPut(size) { mutableListOf() }.add(file)
  }
  val groups = mutableListOf<DuplicateGroupDto>()
  for ((size, files) in bySize) {
    if (files.size < 2) continue
    val byHash = mutableMapOf<String, MutableList<File>>()
    for (file in files) {
      val hash = runCatching { sha256(file) }.getOrNull() ?: continue
      byHash.getOrPut(hash) { mutableListOf() }.add(file)
    }
    for ((hash, matches) in byHash) {
      if (matches.size >= 2) {
        groups +=
          DuplicateGroupDto(
            sizeBytes = size,
            hash = hash,
            paths = matches.map { it.relativeTo(canonicalRoot).path }.sorted(),
          )
      }
    }
  }
  return groups.sortedByDescending { it.sizeBytes }
}

private fun sha256(file: File): String {
  val digest = MessageDigest.getInstance("SHA-256")
  file.inputStream().use { input ->
    val buffer = ByteArray(8192)
    while (true) {
      val read = input.read(buffer)
      if (read < 0) break
      digest.update(buffer, 0, read)
    }
  }
  return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Implements the `find_duplicates` intent: reports byte-identical file groups in the sandbox or (with
 * the user-granted "All files access") shared device storage. Detection only — nothing is deleted or
 * moved; the agent can then relocate duplicates with `move_files`.
 */
object FileDuplicateHandler {
  private const val TAG = "AGFileDuplicateHandler"
  private val MOSHI: Moshi = Moshi.Builder().build()

  /** Scans the sandbox or device storage and returns duplicate groups as JSON. */
  suspend fun findDuplicates(
    context: Context,
    parameters: String,
    dataStoreRepository: DataStoreRepository? = null,
  ): String =
    withContext(Dispatchers.IO) {
      try {
        val params =
          MOSHI.adapter(FindDuplicatesParams::class.java).fromJson(parameters.ifEmpty { "{}" })
            ?: throw IllegalArgumentException("Invalid parameters: $parameters")
        val sandboxRoot = FileSystemHandler.rootDir(context)
        val routed =
          FilePathRouting.route(sandboxRoot, SharedStorage.root(), params.path, params.directory)
        val scanRoot: File
        when (routed.location) {
          FileLocation.DEVICE -> {
            if (!SharedStorage.isGranted()) return@withContext SharedStorage.accessDeniedMessage()
            scanRoot = SharedStorage.root()
          }
          FileLocation.GRANTED_DIRECTORY ->
            return@withContext "failed: find_duplicates covers the sandbox and device storage " +
              "(directory='device'). Use list_files for a granted folder, or scan device storage."
          FileLocation.SANDBOX -> scanRoot = sandboxRoot
        }
        val groups = findDuplicatesWithinRoot(scanRoot, routed.path)
        val scanned = groups.sumOf { it.paths.size }
        MOSHI.adapter(FindDuplicatesResponse::class.java)
          .toJson(FindDuplicatesResponse(groups = groups, scanned = scanned))
      } catch (e: Exception) {
        Log.e(TAG, "find_duplicates failed", e)
        "failed: ${e.message}"
      }
    }
}