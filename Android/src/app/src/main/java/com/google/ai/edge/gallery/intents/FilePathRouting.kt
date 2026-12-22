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

import java.io.File

/** Storage area a file intent operates on. */
enum class FileLocation {
  SANDBOX,
  DEVICE,
  GRANTED_DIRECTORY,
}

/**
 * A tool-provided path resolved to a storage area.
 *
 * @property location Area the operation must target.
 * @property path Path relative to that area's root (empty string = the root itself).
 * @property directory Requested directory name, set only for [FileLocation.GRANTED_DIRECTORY] and
 *   [FileLocation.DEVICE] when the caller named it explicitly.
 */
data class RoutedPath(val location: FileLocation, val path: String, val directory: String = "")

/**
 * Maps the paths a model produces onto the storage areas the file intents support.
 *
 * Models routinely emit absolute device paths (`/sdcard/Download/x.txt`,
 * `/storage/emulated/0/Download/x.txt`) even though the intents take root-relative paths. Without
 * this mapping such a path was silently re-rooted into the sandbox and reported as missing, which
 * made the agent conclude it can only see its own sandbox. Absolute paths are therefore classified
 * explicitly: sandbox-absolute first (the sandbox lives inside shared storage), then device-absolute,
 * and everything else stays sandbox-relative.
 */
object FilePathRouting {
  // Intentional mount-point aliases used only to classify model-provided paths, never opened
  // directly; the canonical root still comes from Environment.getExternalStorageDirectory().
  @Suppress("SdCardPath")
  private val DEVICE_ROOT_ALIASES =
    listOf("/sdcard", "/mnt/sdcard", "/storage/self/primary", "/storage/emulated/0")

  /**
   * Resolves [path] and [directory] into a [RoutedPath].
   *
   * @param sandboxRoot Agent file sandbox root.
   * @param sharedRoot Shared device storage root ([android.os.Environment.getExternalStorageDirectory]).
   * @param path Path as provided by the model; relative or absolute.
   * @param directory Optional explicit directory name (`device` or a granted save directory).
   */
  fun route(sandboxRoot: File, sharedRoot: File, path: String, directory: String?): RoutedPath {
    val requested = directory?.trim().orEmpty()
    val trimmed = path.trim()
    if (requested.isNotEmpty()) {
      val location =
        if (requested == SharedStorage.DEVICE_DIRECTORY) FileLocation.DEVICE
        else FileLocation.GRANTED_DIRECTORY
      return RoutedPath(location = location, path = trimmed, directory = requested)
    }
    sandboxRelativePath(sandboxRoot, trimmed)?.let {
      return RoutedPath(location = FileLocation.SANDBOX, path = it)
    }
    deviceRelativePath(sharedRoot, trimmed)?.let {
      return RoutedPath(location = FileLocation.DEVICE, path = it)
    }
    return RoutedPath(location = FileLocation.SANDBOX, path = trimmed)
  }

  /** Returns the sandbox-relative form of an absolute sandbox path, or null when not applicable. */
  internal fun sandboxRelativePath(sandboxRoot: File, path: String): String? {
    if (!path.startsWith("/")) return null
    val root = sandboxRoot.canonicalFile
    val candidate = File(path).canonicalFile
    val inside =
      candidate == root || candidate.path.startsWith(root.path + File.separator)
    if (!inside) return null
    return if (candidate == root) "" else candidate.relativeTo(root).path
  }

  /**
   * Returns the shared-storage-relative form of an absolute device path, or null when the path is
   * relative or points outside shared storage. Known root aliases are accepted because Android
   * exposes the same storage under several mount points.
   */
  internal fun deviceRelativePath(sharedRoot: File, path: String): String? {
    if (!path.startsWith("/")) return null
    val prefixes = (DEVICE_ROOT_ALIASES + sharedRoot.canonicalFile.path).map { it.trimEnd('/') }
    for (prefix in prefixes) {
      if (path == prefix) return ""
      if (path.startsWith("$prefix/")) return path.removePrefix("$prefix/")
    }
    return null
  }
}