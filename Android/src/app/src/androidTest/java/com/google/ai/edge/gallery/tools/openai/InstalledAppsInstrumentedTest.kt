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

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Exercises [InstalledApps] against the real device PackageManager. The Gallery app itself has a
 * launcher activity, so it must appear in both the launchable and the full installed sets; this
 * also confirms QUERY_ALL_PACKAGES visibility works on Android 11+.
 */
@RunWith(AndroidJUnit4::class)
class InstalledAppsInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val selfPackage = context.packageName

  @Test
  fun launchable_apps_include_self() {
    val apps = InstalledApps.query(context, launchableOnly = true)
    assertTrue("self package missing from launchable apps", apps.any { it.packageName == selfPackage })
  }

  @Test
  fun all_apps_include_self_and_are_nonempty() {
    val apps = InstalledApps.query(context, launchableOnly = false)
    assertTrue("installed app list is empty", apps.isNotEmpty())
    assertTrue(apps.any { it.packageName == selfPackage })
  }

  @Test
  fun filter_by_package_finds_self() {
    val apps = InstalledApps.list(context, selfPackage, launchableOnly = false)
    assertTrue("self package not found by filter", apps.any { it.packageName == selfPackage })
    assertTrue("filter matched unrelated package", apps.all { it.packageName.contains(selfPackage) })
  }

  @Test
  fun launchable_is_subset_of_all() {
    val launchable = InstalledApps.query(context, true).map { it.packageName }.toSet()
    val all = InstalledApps.query(context, false).map { it.packageName }.toSet()
    assertTrue("launchable apps not contained in full set", all.containsAll(launchable))
  }

  @Test
  fun toJson_matches_app_count() {
    val apps = InstalledApps.list(context, "", launchableOnly = true)
    val array = JSONArray(InstalledApps.toJson(apps))
    assertEquals(apps.size, array.length())
    assertTrue(array.getJSONObject(0).has("name"))
    assertTrue(array.getJSONObject(0).has("package"))
  }
}