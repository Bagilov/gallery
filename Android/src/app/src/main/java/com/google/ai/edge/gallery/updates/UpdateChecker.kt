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

package com.google.ai.edge.gallery.updates

import android.content.Context
import com.google.gson.Gson
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Result of an update check (also cached on disk). */
data class UpdateCheckResult(
  val current: String,
  val latest: String?,
  val updateAvailable: Boolean,
  val release: ReleaseInfo?,
  val checkedAtMs: Long,
  val fromCache: Boolean,
  val error: String?,
)

private data class UpdateCheckCache(
  val current: String = "",
  val latest: String? = null,
  val updateAvailable: Boolean = false,
  val release: ReleaseInfo? = null,
  val checkedAtMs: Long = 0L,
)

/**
 * Checks GitHub releases for a newer version, following the clamshell updater conventions:
 * throttled to once a day unless forced, cached on disk for offline use, never throws, and prefers
 * a stable release over a pre-release. It only reports; installing stays manual.
 */
object UpdateChecker {
  const val REPOSITORY = "Bagilov/gallery"
  const val REPO_URL = "https://github.com/Bagilov/gallery"
  const val RELEASES_API = "https://api.github.com/repos/$REPOSITORY/releases?per_page=20"
  const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
  private const val CACHE_FILE = "update-check.json"
  private const val CONNECT_TIMEOUT_MS = 10_000
  private const val READ_TIMEOUT_MS = 15_000
  private val gson = Gson()

  /** Returns the update state for [currentVersion]; uses the cache unless [force] or stale. */
  suspend fun check(
    context: Context,
    currentVersion: String,
    force: Boolean = false,
  ): UpdateCheckResult =
    withContext(Dispatchers.IO) {
      val now = System.currentTimeMillis()
      val cacheFile = File(context.filesDir, CACHE_FILE)
      val cached = readCache(cacheFile)
      if (
        !force &&
          cached != null &&
          cached.current == currentVersion &&
          now - cached.checkedAtMs < CHECK_INTERVAL_MS
      ) {
        return@withContext cached.toResult(fromCache = true, error = null)
      }
      return@withContext try {
        val release = selectUpdate(currentVersion, fetchReleases())
        val result =
          UpdateCheckResult(
            current = currentVersion,
            latest = release?.version,
            updateAvailable = release != null,
            release = release,
            checkedAtMs = now,
            fromCache = false,
            error = null,
          )
        writeCache(cacheFile, result)
        result
      } catch (e: Exception) {
        UpdateCheckResult(
          current = currentVersion,
          latest = cached?.latest,
          updateAvailable = cached?.updateAvailable ?: false,
          release = cached?.release,
          checkedAtMs = now,
          fromCache = false,
          error = e.message ?: e.javaClass.simpleName,
        )
      }
    }

  private fun fetchReleases(): List<ReleaseInfo> {
    var connection: HttpURLConnection? = null
    try {
      connection =
        (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
          requestMethod = "GET"
          connectTimeout = CONNECT_TIMEOUT_MS
          readTimeout = READ_TIMEOUT_MS
          setRequestProperty("Accept", "application/vnd.github+json")
          setRequestProperty("User-Agent", "AI-Agent-UpdateCheck")
        }
      val code = connection.responseCode
      if (code !in 200..299) error("HTTP $code")
      return parseReleases(connection.inputStream.bufferedReader().use { it.readText() })
    } finally {
      connection?.disconnect()
    }
  }

  private fun readCache(file: File): UpdateCheckCache? {
    if (!file.exists()) return null
    return runCatching { gson.fromJson(file.readText(), UpdateCheckCache::class.java) }.getOrNull()
  }

  private fun writeCache(file: File, result: UpdateCheckResult) {
    runCatching {
      file.writeText(
        gson.toJson(
          UpdateCheckCache(
            current = result.current,
            latest = result.latest,
            updateAvailable = result.updateAvailable,
            release = result.release,
            checkedAtMs = result.checkedAtMs,
          )
        )
      )
    }
  }

  private fun UpdateCheckCache.toResult(fromCache: Boolean, error: String?): UpdateCheckResult =
    UpdateCheckResult(
      current = current,
      latest = latest,
      updateAvailable = updateAvailable,
      release = release,
      checkedAtMs = checkedAtMs,
      fromCache = fromCache,
      error = error,
    )
}
