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

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented check of the Applet runtime headless API v1 from the gallery app process (with the
 * signature permission granted): runtime_info, job-based install → run → remove. Requires the
 * Applet runtime app (tech.bagilov.applet) to be installed on the device.
 */
@RunWith(AndroidJUnit4::class)
class AppletApiInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val appletName = "it_api_demo"
  private val commandName = "hi_it_api"

  private val dsl =
    """
    applet it_api_demo
    description "instrumented test applet"
    command hi_it_api
      log "hello from it"
    end
    """
      .trimIndent()

  @Test
  fun job_api_installs_runs_and_removes_applet_headlessly() = runBlocking {
    val info = AppletApi.runtimeInfo(context)
    assumeTrue("Applet runtime headless API is not installed", info != null)
    assertNotNull(info)
    assertEquals(1, info!!.apiVersion)
    assertTrue("features: ${info.features}", info.features.contains("jobs"))
    assertTrue("capabilities: ${info.capabilities}", info.capabilities.contains("log"))

    AppletApi.remove(context, appletName)

    val installed = AppletApi.install(context, dsl, "test")
    assertNotNull(installed)
    assertTrue(
      "install failed: error=${installed?.error} lines=${installed?.lines}",
      installed!!.ok,
    )
    assertTrue(installed.lines.any { it.startsWith("published applet") })
    assertTrue(
      "install result should list capabilities: ${installed.lines}",
      installed.lines.any { it.startsWith("capabilities:") && it.contains("core") },
    )

    val listed = AppletCatalogClient.list(context)
    assertNotNull(listed)
    val entry = listed!!.firstOrNull { it.name == appletName }
    assertNotNull("installed applet should be listed", entry)
    assertTrue("capabilities: ${entry!!.capabilities}", entry.capabilities.contains("core"))

    val run = AppletApi.run(context, appletName, commandName)
    assertNotNull(run)
    assertTrue("run failed: error=${run?.error} lines=${run?.lines}", run!!.ok)
    assertTrue(run.lines.any { it.contains("hello from it") })

    val scheduled =
      AppletApi.schedule(
        context,
        appletName,
        commandName,
        System.currentTimeMillis() + 3_600_000L,
        "IT schedule",
        "message",
      )
    assertNotNull(scheduled)
    assertTrue("schedule failed: ${scheduled?.error}", scheduled!!.ok)
    assertNotNull(scheduled.scheduleId)
    val schedules = AppletApi.listSchedules(context)
    assertNotNull(schedules)
    assertTrue(
      "schedule should be listed: ${schedules?.map { it.id }}",
      schedules!!.any { it.id == scheduled.scheduleId },
    )
    assertEquals(true, AppletApi.cancelSchedule(context, scheduled.scheduleId!!))

    val removed = AppletApi.remove(context, appletName)
    assertNotNull(removed)
    assertTrue("remove failed: error=${removed?.error}", removed!!.ok)
    assertTrue(removed.lines.any { it.startsWith("removed applet") })
  }
}
