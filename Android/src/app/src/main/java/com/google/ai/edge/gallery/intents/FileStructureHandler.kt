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
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Implements the `mkdir`, `move_file`, and `move_files` intents invoked by the agent through
 * `run_intent`.
 *
 * These let the agent organize files in place: create folders and move files or directories into
 * them, both inside the agent sandbox and — with the user-granted "All files access" — across the
 * shared device storage (Download, Documents, DCIM, …). [FilePathRouting] decides which area a path
 * addresses, so absolute device paths emitted by the model reach shared storage. A move stays
 * within one storage area and never overwrites or deletes data; deletion remains sandbox-only via
 * [FileSystemHandler.deleteFile]. `move_files` relocates many files into one folder in a single
 * call so the agent does not pay a model round-trip per file. The pure path logic lives in
 * [makeDirectoryWithinRoot], [moveFileWithinRoot], and [moveBatchWithinRoot] so it can be
 * unit-tested without an Android context.
 */
object FileStructureHandler {
  private const val TAG = "AGFileStructureHandler"

  private val MOSHI: Moshi = Moshi.Builder().build()

  private fun parseParams(parameters: String): FileOperationParams {
    return MOSHI.adapter(FileOperationParams::class.java).fromJson(parameters.ifEmpty { "{}" })
      ?: throw IllegalArgumentException("Invalid parameters: $parameters")
  }

  /** Creates a directory (with parents) in the sandbox or shared device storage. */
  suspend fun makeDirectory(context: Context, parameters: String): String =
    withContext(Dispatchers.IO) {
      try {
        val params = parseParams(parameters)
        val routed =
          FilePathRouting.route(
            FileSystemHandler.rootDir(context),
            SharedStorage.root(),
            params.path,
            params.directory,
          )
        when (routed.location) {
          FileLocation.DEVICE -> {
            if (!SharedStorage.isGranted()) {
              return@withContext SharedStorage.accessDeniedMessage()
            }
            val created = SharedStorage.mkdir(routed.path)
            "succeeded: created directory $created in device storage"
          }
          FileLocation.SANDBOX -> {
            val created = makeDirectoryWithinRoot(FileSystemHandler.rootDir(context), routed.path)
            "succeeded: created directory $created"
          }
          FileLocation.GRANTED_DIRECTORY ->
            "failed: mkdir supports the sandbox and device storage; write_file creates files in a " +
              "granted folder"
        }
      } catch (e: Exception) {
        Log.e(TAG, "mkdir failed", e)
        "failed: ${e.message}"
      }
    }

  /**
   * Moves a file or directory to [FileOperationParams.destination] within the same storage area.
   * Source and destination must resolve to the same area (both sandbox or both device); use
   * `directory: "device"` (or absolute device paths) for both to organize shared storage.
   */
  suspend fun moveFile(context: Context, parameters: String): String =
    withContext(Dispatchers.IO) {
      try {
        val params = parseParams(parameters)
        val destination = params.destination
        if (destination.isNullOrBlank()) {
          return@withContext "failed: move_file requires a destination path"
        }
        val root = FileSystemHandler.rootDir(context)
        val sharedRoot = SharedStorage.root()
        val srcRouted = FilePathRouting.route(root, sharedRoot, params.path, params.directory)
        val dstRouted = FilePathRouting.route(root, sharedRoot, destination, params.directory)
        if (srcRouted.location != dstRouted.location) {
          return@withContext "failed: move_file requires source and destination in the same " +
            "storage area; set directory (e.g. \"device\") for both paths"
        }
        when (srcRouted.location) {
          FileLocation.DEVICE -> {
            if (!SharedStorage.isGranted()) {
              return@withContext SharedStorage.accessDeniedMessage()
            }
            val moved = SharedStorage.move(srcRouted.path, dstRouted.path)
            "succeeded: moved ${srcRouted.path} to $moved in device storage"
          }
          FileLocation.SANDBOX -> {
            val moved = moveFileWithinRoot(root, srcRouted.path, dstRouted.path)
            "succeeded: moved ${srcRouted.path} to $moved"
          }
          FileLocation.GRANTED_DIRECTORY ->
            "failed: move_file supports the sandbox and device storage"
        }
      } catch (e: Exception) {
        Log.e(TAG, "move_file failed", e)
        "failed: ${e.message}"
      }
    }

  /**
   * Moves every path in [FileOperationParams.paths] into the directory
   * [FileOperationParams.destination] in one call. All paths and the destination must resolve to the
   * same storage area. Individual failures (missing source, name collision, escape) are reported
   * without aborting the rest, so a large organize pass completes in a single intent.
   */
  suspend fun moveFiles(context: Context, parameters: String): String =
    withContext(Dispatchers.IO) {
      try {
        val params = parseParams(parameters)
        val sources = params.paths
        if (sources.isNullOrEmpty()) {
          return@withContext "failed: move_files requires a non-empty paths array"
        }
        val destination = params.destination
        if (destination.isNullOrBlank()) {
          return@withContext "failed: move_files requires a destination directory"
        }
        val root = FileSystemHandler.rootDir(context)
        val sharedRoot = SharedStorage.root()
        val dstRouted = FilePathRouting.route(root, sharedRoot, destination, params.directory)
        val routedSources =
          sources.map { FilePathRouting.route(root, sharedRoot, it, params.directory) }
        if (routedSources.any { it.location != dstRouted.location }) {
          return@withContext "failed: move_files requires all paths and the destination in the " +
            "same storage area; set directory (e.g. \"device\") for every path"
        }
        val areaRoot =
          when (dstRouted.location) {
            FileLocation.DEVICE -> {
              if (!SharedStorage.isGranted()) {
                return@withContext SharedStorage.accessDeniedMessage()
              }
              sharedRoot
            }
            FileLocation.SANDBOX -> root
            FileLocation.GRANTED_DIRECTORY ->
              return@withContext "failed: move_files supports the sandbox and device storage"
          }
        val result =
          moveBatchWithinRoot(areaRoot, routedSources.map { it.path }, dstRouted.path)
        val summary =
          "succeeded: moved ${result.moved.size} of ${sources.size} into ${dstRouted.path}"
        val notes = mutableListOf<String>()
        if (result.skipped.isNotEmpty()) {
          notes += "${result.skipped.size} skipped (already exist): " + result.skipped.joinToString("; ")
        }
        if (result.failures.isNotEmpty()) {
          notes += "${result.failures.size} failed: " +
            result.failures.joinToString("; ") { "${it.source}: ${it.reason}" }
        }
        if (notes.isEmpty()) summary else summary + "; " + notes.joinToString("; ")
      } catch (e: Exception) {
        Log.e(TAG, "move_files failed", e)
        "failed: ${e.message}"
      }
    }
}