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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Parameters for the read/write/delete/list file intents.
 *
 * @property path Path relative to the agent file sandbox root (or to [directory] when set). An
 *   empty string refers to the root itself.
 * @property content Text content to persist for a write. Ignored by read/delete/list.
 * @property append Whether a write appends to an existing file instead of replacing it.
 * @property directory Optional name of a user-granted save directory. When set, write/list operate
 *   inside that directory instead of the sandbox.
 * @property fileName Optional target file name used by `export_file`.
 */
@JsonClass(generateAdapter = true)
data class FileOperationParams(
  val path: String = "",
  val content: String? = null,
  val append: Boolean = false,
  val directory: String? = null,
  val fileName: String? = null,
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
 * Implements app-scoped filesystem read/write/list/delete intents invoked by the agent through the
 * `run_intent` tool.
 *
 * The sandbox root lives under the app-specific external files directory so the files are visible
 * to the user (e.g. over USB / a file manager) without requesting any runtime storage permission.
 * Every path is canonicalized and validated against the sandbox root to prevent traversal outside
 * it.
 *
 * Reading and writing arbitrary shared locations (Downloads, Documents, other providers) is not
 * handled here: it requires the Storage Access Framework and an activity-result flow that the
 * current intent dispatch does not yet support.
 */
object FileSystemHandler {
  private const val TAG = "AGFileSystemHandler"
  private const val ROOT_DIR_NAME = "agent_files"

  internal const val MISSING_REPO = "failed: storage repository is not available"

  private val MOSHI: Moshi = Moshi.Builder().build()

  // Upper bound for a single text read. Prevents loading huge files into the model context.
  private const val MAX_READ_BYTES = 1_000_000L

  // Upper bound for a single text write, to avoid filling device storage from one tool call.
  private const val MAX_WRITE_BYTES = 10_000_000L

  /** Returns the sandbox root, creating it on demand. */
  fun rootDir(context: Context): File {
    val base = context.getExternalFilesDir(null) ?: context.filesDir
    val root = File(base, ROOT_DIR_NAME)
    if (!root.exists()) {
      root.mkdirs()
    }
    return root
  }

  /**
   * Parses the tool-provided parameter JSON.
   *
   * Unknown fields are ignored on purpose: the model may add stray keys, and a lenient parse keeps
   * the intent usable instead of failing the whole call.
   */
  private fun parseParams(parameters: String): FileOperationParams {
    return MOSHI.adapter(FileOperationParams::class.java).fromJson(parameters.ifEmpty { "{}" })
      ?: throw IllegalArgumentException("Invalid parameters: $parameters")
  }

  /** Lists a directory under the sandbox (or a granted save directory) as JSON. */
  suspend fun listFiles(
    context: Context,
    parameters: String,
    dataStoreRepository: DataStoreRepository? = null,
  ): String =
    withContext(Dispatchers.IO) {
      try {
        val params = parseParams(parameters)
        val directory = params.directory?.trim().orEmpty()
        if (directory == SharedStorage.DEVICE_DIRECTORY) {
          if (!SharedStorage.isGranted()) {
            return@withContext "failed: all files access is not granted. Ask the user to enable " +
              "it in the Files panel, or use a granted save directory instead."
          }
          val entries = SharedStorage.list(params.path)
          return@withContext MOSHI.adapter(ListFilesResponse::class.java)
            .toJson(ListFilesResponse(files = entries))
        }
        if (directory.isNotEmpty()) {
          val tree =
            SafFileOperations.grantedTrees(context, dataStoreRepository ?: return@withContext MISSING_REPO)
              .find { it.name == directory }
              ?: return@withContext "failed: unknown save directory: $directory"
          val entries = SafFileOperations.listTree(context, tree.uri, params.path)
          return@withContext MOSHI.adapter(ListFilesResponse::class.java)
            .toJson(ListFilesResponse(files = entries))
        }
        val root = rootDir(context).canonicalFile
        val target = resolveWithinRoot(root, params.path)
        if (!target.exists()) {
          return@withContext "failed: path does not exist: ${params.path}"
        }
        if (!target.isDirectory) {
          return@withContext "failed: not a directory: ${params.path}"
        }
        val entries =
          (target.listFiles() ?: emptyArray())
            .sortedBy { it.name.lowercase() }
            .map { entry ->
              FileEntryDto(
                name = entry.name,
                path = entry.relativeTo(root).path,
                isDirectory = entry.isDirectory,
                sizeBytes = if (entry.isFile) entry.length() else 0L,
              )
            }
        MOSHI.adapter(ListFilesResponse::class.java).toJson(ListFilesResponse(files = entries))
      } catch (e: Exception) {
        Log.e(TAG, "list_files failed", e)
        "failed: ${e.message}"
      }
    }

  /** Reads a UTF-8 text file from the sandbox, a granted save directory, or shared storage. */
  suspend fun readFile(
    context: Context,
    parameters: String,
    dataStoreRepository: DataStoreRepository? = null,
  ): String =
    withContext(Dispatchers.IO) {
      try {
        val params = parseParams(parameters)
        val directory = params.directory?.trim().orEmpty()
        if (directory == SharedStorage.DEVICE_DIRECTORY) {
          if (!SharedStorage.isGranted()) {
            return@withContext "failed: all files access is not granted. Ask the user to enable " +
              "it in the Files panel, or use a granted save directory instead."
          }
          val content = SharedStorage.read(params.path)
          return@withContext MOSHI.adapter(ReadFileResponse::class.java)
            .toJson(ReadFileResponse(path = params.path, content = content))
        }
        if (directory.isNotEmpty()) {
          val repo = dataStoreRepository ?: return@withContext MISSING_REPO
          val tree =
            SafFileOperations.grantedTrees(context, repo).find { it.name == directory }
              ?: return@withContext "failed: unknown save directory: $directory"
          val content = SafFileOperations.readFromTree(context, tree.uri, params.path)
          return@withContext MOSHI.adapter(ReadFileResponse::class.java)
            .toJson(ReadFileResponse(path = params.path, content = content))
        }
        val root = rootDir(context)
        val target = resolveWithinRoot(root, params.path)
        if (!target.exists() || !target.isFile) {
          return@withContext "failed: file does not exist: ${params.path}"
        }
        if (target.length() > MAX_READ_BYTES) {
          return@withContext "failed: file too large (${target.length()} bytes)"
        }
        MOSHI.adapter(ReadFileResponse::class.java).toJson(
          ReadFileResponse(path = params.path, content = target.readText())
        )
      } catch (e: Exception) {
        Log.e(TAG, "read_file failed", e)
        "failed: ${e.message}"
      }
    }

  /** Writes (or appends) UTF-8 text to a file under the sandbox or a granted save directory. */
  suspend fun writeFile(
    context: Context,
    parameters: String,
    dataStoreRepository: DataStoreRepository? = null,
  ): String =
    withContext(Dispatchers.IO) {
      try {
        val params = parseParams(parameters)
        val content = params.content ?: ""
        if (content.length > MAX_WRITE_BYTES) {
          return@withContext "failed: content too large (${content.length} chars)"
        }
        val directory = params.directory?.trim().orEmpty()
        if (directory == SharedStorage.DEVICE_DIRECTORY) {
          if (!SharedStorage.isGranted()) {
            return@withContext "failed: all files access is not granted. Ask the user to enable " +
              "it in the Files panel, or use a granted save directory instead."
          }
          val written = SharedStorage.write(params.path, content, params.append)
          return@withContext "succeeded: wrote ${content.length} chars to $written in device storage"
        }
        if (directory.isNotEmpty()) {
          val repo = dataStoreRepository ?: return@withContext MISSING_REPO
          val tree =
            SafFileOperations.grantedTrees(context, repo).find { it.name == directory }
              ?: return@withContext "failed: unknown save directory: $directory. " +
                "Use list_save_directories to see granted directories, or choose_save_directory " +
                "to ask the user for a new one."
          val written =
            SafFileOperations.writeToTree(context, tree.uri, params.path, content, params.append)
          return@withContext "succeeded: wrote ${content.length} chars to $written in \"$directory\""
        }
        val root = rootDir(context)
        val target = resolveWithinRoot(root, params.path)
        if (target.isDirectory) {
          return@withContext "failed: path is a directory: ${params.path}"
        }
        target.parentFile?.mkdirs()
        if (params.append && target.exists()) {
          target.appendText(content)
        } else {
          target.writeText(content)
        }
        "succeeded: wrote ${content.length} chars to ${params.path}"
      } catch (e: Exception) {
        Log.e(TAG, "write_file failed", e)
        "failed: ${e.message}"
      }
    }

  /** Deletes a file or directory (recursively) under the sandbox. The root itself is protected. */
  suspend fun deleteFile(context: Context, parameters: String): String =
    withContext(Dispatchers.IO) {
      try {
        val params = parseParams(parameters)
        val root = rootDir(context)
        val target = resolveWithinRoot(root, params.path)
        if (target == root.canonicalFile) {
          return@withContext "failed: refusing to delete the sandbox root"
        }
        if (!target.exists()) {
          return@withContext "failed: path does not exist: ${params.path}"
        }
        val deleted = target.deleteRecursively()
        if (deleted) "succeeded: deleted ${params.path}" else "failed: could not delete ${params.path}"
      } catch (e: Exception) {
        Log.e(TAG, "delete_file failed", e)
        "failed: ${e.message}"
      }
    }
}