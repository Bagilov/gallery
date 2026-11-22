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
import com.google.ai.edge.gallery.tools.ChooseSaveDirectoryToolAction
import com.google.ai.edge.gallery.tools.PickFilesToolAction
import com.google.ai.edge.gallery.tools.ToolAction
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.withContext

/** Parameters for the `pick_file` intent. */
@JsonClass(generateAdapter = true)
data class PickFileParams(val mime_types: List<String>? = null)

/** JSON payload returned by `pick_file`. */
@JsonClass(generateAdapter = true) data class PickFilesResponse(val files: List<String>)

/** JSON payload returned by `list_save_directories`. */
@JsonClass(generateAdapter = true)
data class SaveDirectoriesResponse(val directories: List<String>)

/** JSON payload returned by `choose_save_directory`. */
@JsonClass(generateAdapter = true) data class ChooseDirectoryResponse(val directory: String)

/**
 * File intents that need the system UI: picking documents from the device filesystem and granting
 * save directories. The UI side is driven through [ToolAction]s on the agent action channel; the
 * intents suspend until the user completes or cancels the picker.
 */
object SafIntentHandler {
  private const val TAG = "AGSafIntentHandler"
  private val MOSHI: Moshi = Moshi.Builder().build()

  /** Asks the user to pick files; imports them into the sandbox and returns their paths. */
  suspend fun pickFile(
    context: Context,
    parameters: String,
    actionChannel: SendChannel<ToolAction>?,
  ): String =
    withContext(Dispatchers.IO) {
      try {
        if (actionChannel == null) return@withContext "failed: no UI channel available"
        val params =
          MOSHI.adapter(PickFileParams::class.java).fromJson(parameters.ifEmpty { "{}" })
        val action = PickFilesToolAction(mimeTypes = params?.mime_types ?: emptyList())
        actionChannel.send(action)
        val paths = action.result.await()
        if (paths.isEmpty()) return@withContext "failed: no files were picked"
        MOSHI.adapter(PickFilesResponse::class.java).toJson(PickFilesResponse(files = paths))
      } catch (e: Exception) {
        Log.e(TAG, "pick_file failed", e)
        "failed: ${e.message}"
      }
    }

  /** Asks the user to grant a save directory; returns its display name. */
  suspend fun chooseSaveDirectory(actionChannel: SendChannel<ToolAction>?): String =
    withContext(Dispatchers.IO) {
      try {
        if (actionChannel == null) return@withContext "failed: no UI channel available"
        val action = ChooseSaveDirectoryToolAction()
        actionChannel.send(action)
        val name = action.result.await()
        if (name.isEmpty()) return@withContext "failed: user cancelled the directory picker"
        MOSHI.adapter(ChooseDirectoryResponse::class.java)
          .toJson(ChooseDirectoryResponse(directory = name))
      } catch (e: Exception) {
        Log.e(TAG, "choose_save_directory failed", e)
        "failed: ${e.message}"
      }
    }

  /** Lists the user-granted save directories. */
  suspend fun listSaveDirectories(
    context: Context,
    dataStoreRepository: DataStoreRepository?,
  ): String =
    withContext(Dispatchers.IO) {
      try {
        val repo = dataStoreRepository ?: return@withContext FileSystemHandler.MISSING_REPO
        val names = SafFileOperations.grantedTrees(context, repo).map { it.name }
        MOSHI.adapter(SaveDirectoriesResponse::class.java)
          .toJson(SaveDirectoriesResponse(directories = names))
      } catch (e: Exception) {
        Log.e(TAG, "list_save_directories failed", e)
        "failed: ${e.message}"
      }
    }

  /** Copies a file from shared device storage into the sandbox (requires all files access). */
  suspend fun importDeviceFile(context: Context, parameters: String): String =
    withContext(Dispatchers.IO) {
      try {
        if (!SharedStorage.isGranted()) {
          return@withContext "failed: all files access is not granted. Ask the user to enable it " +
            "in the Files panel, or use pick_file instead."
        }
        val params =
          MOSHI.adapter(FileOperationParams::class.java).fromJson(parameters.ifEmpty { "{}" })
            ?: return@withContext "failed: invalid parameters"
        val imported = SharedStorage.importToSandbox(context, params.path)
        "succeeded: imported device file to $imported"
      } catch (e: Exception) {
        Log.e(TAG, "import_device_file failed", e)
        "failed: ${e.message}"
      }
    }

  /** Exports a sandbox file into a granted save directory, prompting for a grant when needed. */
  suspend fun exportFile(
    context: Context,
    parameters: String,
    dataStoreRepository: DataStoreRepository?,
    actionChannel: SendChannel<ToolAction>?,
  ): String =
    withContext(Dispatchers.IO) {
      try {
        val repo = dataStoreRepository ?: return@withContext FileSystemHandler.MISSING_REPO
        val params =
          MOSHI.adapter(FileOperationParams::class.java).fromJson(parameters.ifEmpty { "{}" })
            ?: return@withContext "failed: invalid parameters"
        val root = FileSystemHandler.rootDir(context)
        val source = resolveWithinRoot(root, params.path)
        if (!source.exists() || !source.isFile) {
          return@withContext "failed: file does not exist: ${params.path}"
        }
        val trees = SafFileOperations.grantedTrees(context, repo)
        val requested = params.directory?.trim().orEmpty()
        val tree =
          when {
            requested.isNotEmpty() ->
              trees.find { it.name == requested }
                ?: return@withContext "failed: unknown save directory: $requested"
            trees.size == 1 -> trees.first()
            trees.isEmpty() -> {
              if (actionChannel == null) {
                return@withContext "failed: no save directory granted. Use choose_save_directory first."
              }
              val action = ChooseSaveDirectoryToolAction()
              actionChannel.send(action)
              val name = action.result.await()
              if (name.isEmpty()) return@withContext "failed: user cancelled the directory picker"
              SafFileOperations.grantedTrees(context, repo).find { it.name == name }
                ?: return@withContext "failed: granted directory not found"
            }
            else ->
              return@withContext "failed: several save directories are granted " +
                "(${trees.joinToString { it.name }}); specify one via the directory parameter"
          }
        val written =
          SafFileOperations.exportFile(context, tree.uri, source, params.fileName?.trim().orEmpty())
        "succeeded: exported ${params.path} to \"${tree.name}\"/$written"
      } catch (e: Exception) {
        Log.e(TAG, "export_file failed", e)
        "failed: ${e.message}"
      }
    }
}