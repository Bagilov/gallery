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
 * Parameters for the `search_files` intent.
 *
 * @property query Case-insensitive text matched against file names and, when [searchContent] is set,
 *   against the text content of small non-binary files. Must not be blank.
 * @property path Directory to search, relative to the storage root (empty = the whole root).
 * @property directory `device` for shared storage, or omitted for the agent sandbox.
 * @property maxResults Maximum number of hits to return (clamped to 1..100).
 * @property searchContent Whether to also match inside text file content, not only file names.
 */
@JsonClass(generateAdapter = true)
data class SearchFilesParams(
  val query: String = "",
  val path: String = "",
  val directory: String? = null,
  val maxResults: Int = 20,
  val searchContent: Boolean = true,
)

/** A single search hit returned by [FileSearchHandler.searchFiles]. */
@JsonClass(generateAdapter = true)
data class SearchHitDto(
  val name: String,
  val path: String,
  val sizeBytes: Long,
  val matchedIn: String,
  val snippet: String,
)

/** JSON payload returned by [FileSearchHandler.searchFiles]. */
@JsonClass(generateAdapter = true)
data class SearchFilesResponse(
  val query: String,
  val hits: List<SearchHitDto>,
  val scanned: Int,
  val truncated: Boolean,
)

/** Upper bound for reading a file's content during a search, mirroring the text-read limit. */
internal const val SEARCH_MAX_CONTENT_BYTES = 1_000_000L

/** Upper bound on files visited in one search, so a whole-device walk stays bounded. */
internal const val SEARCH_MAX_SCAN_FILES = 20_000

/** Hard cap on returned hits regardless of the requested [SearchFilesParams.maxResults]. */
internal const val SEARCH_MAX_RESULTS_CAP = 100

/** Outcome of a pure search: the hits plus how many files were scanned and whether results were capped. */
internal data class SearchOutcome(
  val hits: List<SearchHitDto>,
  val scanned: Int,
  val truncated: Boolean,
)

/**
 * Searches [root] for files whose name or text content contains [query] (case-insensitive).
 *
 * Pure path/content logic shared by the sandbox and device-storage `search_files` intents; exercised
 * directly by unit tests with a temporary root. Hidden files (leading dot) are skipped. Content
 * matching only reads small non-binary files, so binary documents are matched by name only. The walk
 * stops once [maxResults] hits are collected or [maxFiles] files are scanned, reporting `truncated`.
 *
 * @throws IllegalArgumentException if [query] is blank or [scopePath] is missing or not a directory.
 * @throws SecurityException if [scopePath] escapes [root].
 */
internal fun searchWithinRoot(
  root: File,
  query: String,
  scopePath: String,
  maxResults: Int,
  searchContent: Boolean,
  maxFiles: Int = SEARCH_MAX_SCAN_FILES,
): SearchOutcome {
  val needle = query.trim()
  require(needle.isNotEmpty()) { "query must not be empty" }
  val limit = maxResults.coerceIn(1, SEARCH_MAX_RESULTS_CAP)
  val scope = resolveWithinRoot(root, scopePath)
  if (!scope.exists()) throw IllegalArgumentException("path does not exist: $scopePath")
  if (!scope.isDirectory) throw IllegalArgumentException("not a directory: $scopePath")
  val canonicalRoot = root.canonicalFile
  val hits = mutableListOf<SearchHitDto>()
  var scanned = 0
  var truncated = false
  for (file in scope.walkTopDown()) {
    if (!file.isFile || file.name.startsWith(".")) continue
    if (hits.size >= limit || scanned >= maxFiles) {
      truncated = true
      break
    }
    scanned++
    var matchedIn = ""
    var snippet = ""
    if (file.name.contains(needle, ignoreCase = true)) {
      matchedIn = "name"
    } else if (searchContent && file.length() <= SEARCH_MAX_CONTENT_BYTES && !isBinaryName(file.name)) {
      val text = runCatching { file.readText() }.getOrNull()
      val index = text?.indexOf(needle, ignoreCase = true) ?: -1
      if (text != null && index >= 0) {
        matchedIn = "content"
        snippet = snippetAround(text, index, needle.length)
      }
    }
    if (matchedIn.isNotEmpty()) {
      hits +=
        SearchHitDto(
          name = file.name,
          path = file.relativeTo(canonicalRoot).path,
          sizeBytes = file.length(),
          matchedIn = matchedIn,
          snippet = snippet,
        )
    }
  }
  return SearchOutcome(hits, scanned, truncated)
}

// Extensions whose content is binary or a zipped container, so a text search inside them is useless.
private val BINARY_EXTENSIONS =
  setOf(
    "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "mp4", "mkv", "avi", "mov", "mp3", "wav",
    "ogg", "m4a", "flac", "pdf", "zip", "rar", "7z", "tar", "gz", "apk", "aab", "so", "bin", "dex",
    "ttf", "otf", "woff", "woff2", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
  )

private fun isBinaryName(name: String): Boolean =
  name.substringAfterLast('.', "").lowercase() in BINARY_EXTENSIONS

private fun snippetAround(text: String, index: Int, length: Int): String {
  val start = (index - 30).coerceAtLeast(0)
  val end = (index + length + 30).coerceAtMost(text.length)
  return text.substring(start, end).replace(Regex("\\s+"), " ").trim()
}

/**
 * Implements the `search_files` intent: finds files by name and text content in the agent sandbox or
 * (with the user-granted "All files access") shared device storage. Granted SAF folders are not
 * walked; the response directs the agent to device storage or `list_files` for those.
 */
object FileSearchHandler {
  private const val TAG = "AGFileSearchHandler"
  private val MOSHI: Moshi = Moshi.Builder().build()

  /** Searches the sandbox or device storage and returns matching paths as JSON. */
  suspend fun searchFiles(
    context: Context,
    parameters: String,
    dataStoreRepository: DataStoreRepository? = null,
  ): String =
    withContext(Dispatchers.IO) {
      try {
        val params =
          MOSHI.adapter(SearchFilesParams::class.java).fromJson(parameters.ifEmpty { "{}" })
            ?: throw IllegalArgumentException("Invalid parameters: $parameters")
        if (params.query.isBlank()) return@withContext "failed: query must not be empty"
        val sandboxRoot = FileSystemHandler.rootDir(context)
        val routed =
          FilePathRouting.route(sandboxRoot, SharedStorage.root(), params.path, params.directory)
        val searchRoot: File
        when (routed.location) {
          FileLocation.DEVICE -> {
            if (!SharedStorage.isGranted()) return@withContext SharedStorage.accessDeniedMessage()
            searchRoot = SharedStorage.root()
          }
          FileLocation.GRANTED_DIRECTORY ->
            return@withContext "failed: search_files covers the sandbox and device storage " +
              "(directory='device'). Use list_files for a granted folder, or search device storage."
          FileLocation.SANDBOX -> searchRoot = sandboxRoot
        }
        val outcome =
          searchWithinRoot(
            searchRoot,
            params.query,
            routed.path,
            params.maxResults,
            params.searchContent,
          )
        MOSHI.adapter(SearchFilesResponse::class.java)
          .toJson(
            SearchFilesResponse(
              query = params.query.trim(),
              hits = outcome.hits,
              scanned = outcome.scanned,
              truncated = outcome.truncated,
            )
          )
      } catch (e: Exception) {
        Log.e(TAG, "search_files failed", e)
        "failed: ${e.message}"
      }
    }
}