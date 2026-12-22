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
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.net.toUri

/**
 * Builds the system settings intents used to grant the agent broad device access, and reports
 * whether the install is sideloaded (which triggers Android's "restricted settings" block on the
 * accessibility service).
 *
 * Every intent returned here is pre-resolved against the [PackageManager] so launching it does not
 * dead-end: the all-files helper falls back from the per-app page to the global list and finally to
 * the app's details page, which always exists.
 */
object AccessSettings {
  private const val PLAY_STORE_INSTALLER = "com.android.vending"

  /** Per-app "All files access" toggle, falling back to the global list then the app details page. */
  fun allFilesAccessIntent(context: Context): Intent {
    val packageUri = "package:${context.packageName}".toUri()
    val candidates =
      listOf(
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri),
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        appDetailsIntent(context),
      )
    return firstResolvable(context, candidates) ?: candidates.last()
  }

  /** System accessibility settings, where the device-control service is enabled. */
  fun accessibilitySettingsIntent(): Intent =
    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

  /**
   * The app's own details page. On sideloaded installs its overflow menu holds "Allow restricted
   * settings", which must be enabled before the accessibility service can be turned on.
   */
  fun appDetailsIntent(context: Context): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

  /** True when the app was not installed from the Play Store (adb or a sideloaded APK). */
  fun isSideloaded(context: Context): Boolean = installerPackageName(context) != PLAY_STORE_INSTALLER

  /**
   * Guidance for enabling the accessibility service on a sideloaded install, or an empty string
   * when the install source does not trigger the restricted-settings block.
   */
  fun restrictedSettingsHint(context: Context): String =
    if (!isSideloaded(context)) {
      ""
    } else {
      " This app was sideloaded, so Android may hide or grey out the service as a 'Restricted " +
        "setting'. If it is missing or cannot be enabled, call computer_use with " +
        "{\"action\":\"app_info\"}, then in App info tap the top-right menu and choose 'Allow " +
        "restricted settings', return to Accessibility and enable the service."
    }

  private fun installerPackageName(context: Context): String? =
    try {
      context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
    } catch (e: PackageManager.NameNotFoundException) {
      null
    }

  private fun firstResolvable(context: Context, candidates: List<Intent>): Intent? =
    candidates.firstOrNull { it.resolveActivity(context.packageManager) != null }
}