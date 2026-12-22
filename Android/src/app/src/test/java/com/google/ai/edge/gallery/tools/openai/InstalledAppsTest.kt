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

import com.google.ai.edge.gallery.tools.openai.InstalledApps.AppInfo
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InstalledAppsTest {
  private val apps =
    listOf(
      AppInfo("Telegram", "org.telegram.messenger"),
      AppInfo("Settings", "com.android.settings"),
      AppInfo("Chrome", "com.android.chrome"),
      AppInfo("edge gallery", "com.google.ai.edge.gallery"),
    )

  @Test
  fun filterAndSort_empty_query_returns_all_sorted_by_label() {
    val result = InstalledApps.filterAndSort(apps, "")
    assertEquals(listOf("Chrome", "edge gallery", "Settings", "Telegram"), result.map { it.label })
  }

  @Test
  fun filterAndSort_matches_label_case_insensitively() {
    val result = InstalledApps.filterAndSort(apps, "tele")
    assertEquals(listOf("org.telegram.messenger"), result.map { it.packageName })
  }

  @Test
  fun filterAndSort_matches_package_name() {
    val result = InstalledApps.filterAndSort(apps, "com.android")
    assertEquals(listOf("Chrome", "Settings"), result.map { it.label })
  }

  @Test
  fun filterAndSort_trims_query_whitespace() {
    assertEquals(1, InstalledApps.filterAndSort(apps, "  chrome  ").size)
  }

  @Test
  fun filterAndSort_no_match_returns_empty() {
    assertTrue(InstalledApps.filterAndSort(apps, "nonexistent-app").isEmpty())
  }

  @Test
  fun filterAndSort_tie_breaks_on_package_name() {
    val tied = listOf(AppInfo("Same", "z.pkg"), AppInfo("Same", "a.pkg"))
    assertEquals(listOf("a.pkg", "z.pkg"), InstalledApps.filterAndSort(tied, "").map { it.packageName })
  }

  @Test
  fun toJson_empty_list_is_empty_array() {
    assertEquals("[]", InstalledApps.toJson(emptyList()))
  }

  @Test
  fun toJson_round_trips_name_and_package() {
    val json = JsonParser.parseString(InstalledApps.toJson(apps)).asJsonArray
    assertEquals(4, json.size())
    val first = json[0].asJsonObject
    assertEquals("Telegram", first.get("name").asString)
    assertEquals("org.telegram.messenger", first.get("package").asString)
  }

  @Test
  fun toJson_escapes_special_characters() {
    val tricky = listOf(AppInfo("A \"quoted\" \\ name", "com.example.app"))
    val parsed = JsonParser.parseString(InstalledApps.toJson(tricky)).asJsonArray
    assertEquals("A \"quoted\" \\ name", parsed[0].asJsonObject.get("name").asString)
  }
}