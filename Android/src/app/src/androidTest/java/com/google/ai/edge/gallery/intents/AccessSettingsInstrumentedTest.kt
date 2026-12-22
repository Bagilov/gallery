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

import android.content.Intent
import android.provider.Settings
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The settings intents used to grant broad device access must always resolve to a real activity,
 * so launching them never dead-ends or crashes on OEM builds. Also verifies sideload detection,
 * which drives the "restricted settings" guidance for the accessibility service.
 */
@RunWith(AndroidJUnit4::class)
class AccessSettingsInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val packageManager = context.packageManager

  @Test
  fun allFilesAccessIntent_resolvesToASettingsActivity() {
    val intent = AccessSettings.allFilesAccessIntent(context)
    assertNotNull(intent.resolveActivity(packageManager))
    assertTrue(
      intent.action in
        setOf(
          Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
          Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION,
          Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        )
    )
  }

  @Test
  fun allFilesAccessIntent_prefersPerAppPageWhenResolvable() {
    val perApp =
      Intent(
        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        "package:${context.packageName}".toUri(),
      )
    if (perApp.resolveActivity(packageManager) != null) {
      val intent = AccessSettings.allFilesAccessIntent(context)
      assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, intent.action)
      assertEquals("package:${context.packageName}", intent.data.toString())
    }
  }

  @Test
  fun appDetailsIntent_targetsThisPackageAndResolves() {
    val intent = AccessSettings.appDetailsIntent(context)
    assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
    assertEquals("package:${context.packageName}", intent.data.toString())
    assertNotNull(intent.resolveActivity(packageManager))
  }

  @Test
  fun accessibilitySettingsIntent_resolves() {
    val intent = AccessSettings.accessibilitySettingsIntent()
    assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, intent.action)
    assertNotNull(intent.resolveActivity(packageManager))
  }

  @Test
  fun isSideloaded_trueForInstrumentedInstall() {
    // The test APK is installed via adb, never from the Play Store.
    assertTrue(AccessSettings.isSideloaded(context))
  }

  @Test
  fun restrictedSettingsHint_mentionsRestrictedSettingWhenSideloaded() {
    val hint = AccessSettings.restrictedSettingsHint(context)
    assertTrue(AccessSettings.isSideloaded(context))
    assertTrue(hint.contains("Restricted"))
    assertTrue(hint.contains("app_info"))
  }
}