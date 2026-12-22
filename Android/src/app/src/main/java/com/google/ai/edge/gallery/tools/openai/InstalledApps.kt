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
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * Lists installed applications through [PackageManager], backing the `list_apps` agent tool.
 *
 * On Android 11+ package visibility is filtered; the app declares `QUERY_ALL_PACKAGES` so the full
 * installed set is returned. OEMs that ignore that permission fall back to the launcher-resolved
 * apps (intent resolution auto-grants visibility), unioned into the full set. The PackageManager
 * query is isolated in [query]; filtering, sorting and serialization are pure functions so they can
 * be unit-tested on the JVM.
 */
object InstalledApps {
  /** One installed app: its user-visible label and its package name. */
  data class AppInfo(val label: String, val packageName: String)

  /** Queries installed apps. [launchableOnly] restricts to apps that have a launcher icon. */
  fun query(context: Context, launchableOnly: Boolean): List<AppInfo> {
    val pm = context.packageManager
    val apps = if (launchableOnly) launcherApps(pm) else installedApplications(pm)
    return apps.distinctBy { it.packageName }.map {
      AppInfo(label = pm.getApplicationLabel(it).toString(), packageName = it.packageName)
    }
  }

  /** Filters by [query] against label or package name (case-insensitive) and sorts by label. */
  fun filterAndSort(apps: List<AppInfo>, query: String): List<AppInfo> {
    val q = query.trim().lowercase()
    return apps
      .filter {
        q.isEmpty() || it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
      }
      .sortedWith(compareBy({ it.label.lowercase() }, { it.packageName }))
  }

  /** Convenience: query then filter/sort. */
  fun list(context: Context, query: String, launchableOnly: Boolean): List<AppInfo> =
    filterAndSort(query(context, launchableOnly), query)

  /** Serializes [apps] to a JSON array of {name, package} for the model. */
  fun toJson(apps: List<AppInfo>): String {
    val array = JsonArray()
    for (app in apps) {
      val obj = JsonObject()
      obj.addProperty("name", app.label)
      obj.addProperty("package", app.packageName)
      array.add(obj)
    }
    return Gson().toJson(array)
  }

  private fun installedApplications(pm: PackageManager): List<ApplicationInfo> {
    val installed =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
      } else {
        // Legacy int overload is the only option below API 33.
        @Suppress("DEPRECATION") pm.getInstalledApplications(0)
      }
    // Some OEMs (e.g. ColorOS) ignore QUERY_ALL_PACKAGES for getInstalledApplications, returning
    // only the caller's own package. Launcher resolution auto-grants package visibility, so union
    // it in: this keeps a useful full set and guarantees the launchable set is a subset of it.
    return (installed + launcherApps(pm)).distinctBy { it.packageName }
  }

  private fun launcherApps(pm: PackageManager): List<ApplicationInfo> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolved =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
      } else {
        // Legacy int overload is the only option below API 33.
        @Suppress("DEPRECATION") pm.queryIntentActivities(intent, 0)
      }
    return resolved.map { it.activityInfo.applicationInfo }
  }
}