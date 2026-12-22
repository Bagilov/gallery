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
import android.net.Uri
import kotlinx.coroutines.delay

/** One applet installed in the Applet runtime, as shown by the Applets screen. */
data class InstalledApplet(
  val name: String,
  val description: String,
  val commands: List<String>,
  val capabilities: List<String> = emptyList(),
)

/**
 * Reads the installed applets from the Applet runtime's read-only content provider
 * (`content://tech.bagilov.applet.catalog/applets`). Returns null when the Applet app is not
 * installed or the provider cannot be queried.
 */
object AppletCatalogClient {
  private val URI: Uri = Uri.parse("content://tech.bagilov.applet.catalog/applets")

  /**
   * Like [list], but if the provider cannot be reached (the Applet process was killed and the OEM
   * blocks starting it from a provider call) wakes the runtime once and retries.
   */
  suspend fun listAsync(context: Context): List<InstalledApplet>? {
    val first = list(context)
    if (first != null) return first
    if (AppletApi.wake(context)) {
      delay(350L)
      return list(context)
    }
    return null
  }

  fun list(context: Context): List<InstalledApplet>? {
    return try {
      val rows = mutableListOf<InstalledApplet>()
      val cursor =
        context.contentResolver.query(URI, null, null, null, null) ?: return null
      cursor.use { c ->
        while (c.moveToNext()) {
          val name = c.getString(c.getColumnIndexOrThrow("name"))
          val description = c.getString(c.getColumnIndexOrThrow("description"))
          val commands =
            c.getString(c.getColumnIndexOrThrow("commands"))
              .split(',')
              .map { it.trim() }
              .filter { it.isNotEmpty() }
          val capabilitiesIndex = c.getColumnIndex("capabilities")
          val capabilities =
            if (capabilitiesIndex >= 0) {
              c.getString(capabilitiesIndex)
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            } else {
              emptyList()
            }
          rows.add(InstalledApplet(name, description, commands, capabilities))
        }
      }
      rows
    } catch (e: Exception) {
      null
    }
  }
}
