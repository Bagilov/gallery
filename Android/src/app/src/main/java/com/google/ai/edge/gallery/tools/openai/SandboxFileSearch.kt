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

package com.google.ai.edge.gallery.tools.openai

import android.content.Context
import com.google.ai.edge.gallery.data.DataStoreRepository
import com.google.ai.edge.gallery.intents.FileSystemHandler
import com.google.ai.edge.gallery.intents.FilePathRouting
import com.google.ai.edge.gallery.intents.SafFileOperations
import com.google.ai.edge.gallery.intents.SharedStorage
import com.google.ai.edge.gallery.intents.resolveWithinRoot
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File

private const val MAX_SEARCH_FILE_BYTES = 512_000L
private const val SNIPPET_RADIUS = 40

/**
 * Implements `file_search` over the app's agent file sandbox: it matches the query against file
 * names and text contents and returns ranked hits with a short snippet.
 *
 * It intentionally mirrors the sandbox used by the file-manager intents ([FileSystemHandler]), so
 * files created with `write_file` are searchable here.
 */
object SandboxFileSearch {
  /** A single search hit. */
  data class Hit(val path: String, val line: Int, val snippet: String)

  /** Searches [basePath] (relative to the sandbox root) for [query]. */
  fun search(context: Context, query: String, basePath: String, maxResults: Int): List<Hit> =
    searchInRoot(FileSystemHandler.rootDir(context), query, basePath, maxResults)

  /**
   * Searches across every reachable root: the sandbox, all user-granted SAF directories (hits
   * prefixed `tree:<name>/`) and, when all files access is granted, the shared device storage
   * (hits prefixed `device:`). [scope] narrows the search: empty = everywhere, `device` = shared
   * storage, a granted directory name = that tree, an absolute device path (`/sdcard/Download`) =
   * that device folder, anything else = a sandbox subpath.
   */
  fun searchDevice(
    context: Context,
    dataStoreRepository: DataStoreRepository?,
    query: String,
    scope: String,
    maxResults: Int,
  ): List<Hit> {
    if (query.isBlank()) return emptyList()
    val limit = maxResults.coerceIn(1, 50)
    val trimmedScope = scope.trim()
    val trees =
      dataStoreRepository?.let { SafFileOperations.grantedTrees(context, it) } ?: emptyList()
    val deviceSubPath = FilePathRouting.deviceRelativePath(SharedStorage.root(), trimmedScope)
    if (deviceSubPath != null) {
      if (!SharedStorage.isGranted()) return emptyList()
      return searchInRoot(SharedStorage.root(), query, deviceSubPath, limit).map {
        it.copy(path = "device:${it.path}")
      }
    }
    if (trimmedScope == SharedStorage.DEVICE_DIRECTORY) {
      if (!SharedStorage.isGranted()) return emptyList()
      return searchInRoot(SharedStorage.root(), query, "", limit).map {
        it.copy(path = "device:${it.path}")
      }
    }
    val namedTree = trees.find { it.name == trimmedScope }
    if (namedTree != null) {
      return SafFileOperations.searchTree(context, namedTree.uri, query, limit).map {
        Hit(path = "tree:${namedTree.name}/${it.path}", line = it.line, snippet = it.snippet)
      }
    }
    if (trimmedScope.isNotEmpty()) {
      return searchInRoot(FileSystemHandler.rootDir(context), query, trimmedScope, limit)
    }
    val hits = mutableListOf<Hit>()
    hits += searchInRoot(FileSystemHandler.rootDir(context), query, "", limit - hits.size)
    for (tree in trees) {
      if (hits.size >= limit) break
      hits +=
        SafFileOperations.searchTree(context, tree.uri, query, limit - hits.size).map {
          Hit(path = "tree:${tree.name}/${it.path}", line = it.line, snippet = it.snippet)
        }
    }
    if (hits.size < limit && SharedStorage.isGranted()) {
      hits +=
        searchInRoot(SharedStorage.root(), query, "", limit - hits.size).map {
          it.copy(path = "device:${it.path}")
        }
    }
    return hits.take(limit)
  }

  /** Pure filesystem search used by [search]; also exercised directly by unit tests. */
  internal fun searchInRoot(root: File, query: String, basePath: String, maxResults: Int): List<Hit> {
    if (query.isBlank()) return emptyList()
    val canonicalRoot = root.canonicalFile
    val limit = maxResults.coerceIn(1, 50)
    val start = resolveWithinRoot(canonicalRoot, basePath)
    if (!start.exists()) {
      return emptyList()
    }
    val needle = query.lowercase()
    val hits = mutableListOf<Hit>()
    val files = if (start.isDirectory) start.walkTopDown().filter { it.isFile } else sequenceOf(start)
    for (file in files) {
      if (hits.size >= limit) break
      val relative = file.relativeTo(canonicalRoot).path
      if (file.name.lowercase().contains(needle)) {
        hits.add(Hit(path = relative, line = 0, snippet = "file name match"))
        continue
      }
      if (file.length() > MAX_SEARCH_FILE_BYTES) continue
      searchFile(file, relative, needle, hits, limit)
    }
    return hits
  }

  /** Serializes [hits] to a JSON string for the model. */
  fun toJson(hits: List<Hit>): String {
    val array = JsonArray()
    for (hit in hits) {
      val obj = JsonObject()
      obj.addProperty("path", hit.path)
      obj.addProperty("line", hit.line)
      obj.addProperty("snippet", hit.snippet)
      array.add(obj)
    }
    return Gson().toJson(array)
  }

  private fun searchFile(
    file: File,
    relative: String,
    needle: String,
    hits: MutableList<Hit>,
    limit: Int,
  ) {
    val text =
      try {
        file.readText()
      } catch (e: Exception) {
        return
      }
    var lineNumber = 0
    for (line in text.lineSequence()) {
      lineNumber++
      val index = line.lowercase().indexOf(needle)
      if (index >= 0) {
        val start = (index - SNIPPET_RADIUS).coerceAtLeast(0)
        val end = (index + needle.length + SNIPPET_RADIUS).coerceAtMost(line.length)
        hits.add(Hit(path = relative, line = lineNumber, snippet = line.substring(start, end).trim()))
        if (hits.size >= limit) return
      }
    }
  }
}