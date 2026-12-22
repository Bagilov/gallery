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
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Downloads the APK attached to a GitHub release and hands it to the system package installer
 * (explicit user consent is always required by Android). Download follows GitHub's redirect to the
 * CDN; the APK is stored under `cacheDir/updates/` shared through the app's FileProvider.
 */
object UpdateInstaller {
  private const val UPDATES_DIR = "updates"
  private const val MAX_REDIRECTS = 5
  private const val CONNECT_TIMEOUT_MS = 15_000
  private const val READ_TIMEOUT_MS = 60_000
  private const val MIME_APK = "application/vnd.android.package-archive"

  /** Whether the user allows this app to install packages (Android 8+). */
  fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

  /** Opens the system screen where the user allows installing unknown apps for this app. */
  fun openInstallPermissionSettings(context: Context) {
    val intent =
      Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
  }

  /** Downloads the release APK to the app cache and returns the local file. */
  suspend fun download(context: Context, release: ReleaseInfo): File =
    withContext(Dispatchers.IO) {
      val url = release.apkUrl?.takeIf { it.isNotBlank() } ?: error("release has no APK asset")
      val dir = File(context.cacheDir, UPDATES_DIR).apply { mkdirs() }
      val fileName =
        release.apkName?.takeIf { it.isNotBlank() } ?: "gallery-${release.version}.apk"
      val target = File(dir, fileName)
      val part = File(dir, "$fileName.part")
      var connection: HttpURLConnection? = null
      try {
        var current = URL(url)
        var redirects = 0
        var stream: java.io.InputStream? = null
        while (true) {
          val conn =
            (current.openConnection() as HttpURLConnection).apply {
              requestMethod = "GET"
              connectTimeout = CONNECT_TIMEOUT_MS
              readTimeout = READ_TIMEOUT_MS
              instanceFollowRedirects = false
              setRequestProperty("User-Agent", "AI-Agent-UpdateCheck")
              setRequestProperty("Accept", "application/octet-stream")
            }
          val code = conn.responseCode
          if (code in 300..399) {
            val location = conn.getHeaderField("Location")
            conn.disconnect()
            if (location.isNullOrBlank() || ++redirects > MAX_REDIRECTS) {
              error("redirect failed (HTTP $code)")
            }
            current = URL(location)
            continue
          }
          if (code !in 200..299) {
            conn.disconnect()
            error("HTTP $code")
          }
          connection = conn
          stream = conn.inputStream
          break
        }
        stream.use { input -> part.outputStream().use { input!!.copyTo(it) } }
        if (part.length() <= 0L) error("empty download")
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) error("could not store downloaded APK")
        target
      } finally {
        connection?.disconnect()
      }
    }

  /** Opens the system package installer for the downloaded [apk] via the app FileProvider. */
  fun install(context: Context, apk: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", apk)
    val intent =
      Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, MIME_APK)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    context.startActivity(intent)
  }
}
