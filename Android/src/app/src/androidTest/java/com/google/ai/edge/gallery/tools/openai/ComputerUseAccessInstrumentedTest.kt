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
import com.google.ai.edge.gallery.agent.E2EDataStoreRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The device-control grant flow must guide the user to the right settings page and, on sideloaded
 * installs, explain the "restricted settings" workaround instead of dead-ending on an empty
 * accessibility list. These tests exercise the dispatch only; the accessibility service itself is
 * not enabled here.
 */
@RunWith(AndroidJUnit4::class)
class ComputerUseAccessInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val controller = ComputerUseController(context, E2EDataStoreRepository())

  private fun execute(action: String): Map<String, String> =
    runBlocking { controller.execute(action, actionChannel = null) }

  @Test
  fun appInfo_opensAppDetailsWithRestrictedGuidance() {
    val result = execute("{\"action\":\"app_info\"}")
    assertEquals("succeeded", result["status"])
    assertTrue(result.getValue("result").contains("restricted settings"))
  }

  @Test
  fun enable_opensAccessibilityAndMentionsSideloadWorkaround() {
    val result = execute("{\"action\":\"enable\"}")
    assertEquals("succeeded", result["status"])
    val text = result.getValue("result")
    assertTrue(text.contains("accessibility"))
    // The instrumented install is sideloaded, so the restricted-settings hint must be present.
    assertTrue(text.contains("Restricted"))
  }

  @Test
  fun status_reportsWithoutRequiringTheService() {
    val result = execute("{\"action\":\"status\"}")
    assertEquals("succeeded", result["status"])
  }

  @Test
  fun actionWithoutService_failsWithEnableAndRestrictedGuidance() {
    val result = execute("{\"action\":\"screenshot\"}")
    assertEquals("failed", result["status"])
    val error = result.getValue("error")
    assertTrue(error.contains("enable"))
    assertTrue(error.contains("Restricted"))
  }
}