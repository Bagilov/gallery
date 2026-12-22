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

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

/** Unit tests for the pure Applet deep-link builder and schedule time math. */
class AppletBridgeTest {
  @Test
  fun appletRunUri_encodes_name_and_command() {
    assertEquals(
      "applet://run?name=nfc_read&command=read",
      AppletBridge.appletRunUri("nfc_read", "read"),
    )
    assertEquals(
      "applet://run?name=my+applet&command=do+it",
      AppletBridge.appletRunUri("my applet", "do it"),
    )
  }

  @Test
  fun targetTime_adds_delay_same_day() {
    val now = LocalDateTime.of(2026, 11, 25, 10, 0)
    assertEquals(LocalDateTime.of(2026, 11, 25, 10, 10), AppletBridge.targetTime(now, 10))
  }

  @Test
  fun targetTime_crosses_midnight() {
    val now = LocalDateTime.of(2026, 11, 25, 23, 55)
    assertEquals(LocalDateTime.of(2026, 11, 26, 0, 5), AppletBridge.targetTime(now, 10))
  }

  @Test
  fun targetTime_clamps_negative_delay_to_now() {
    val now = LocalDateTime.of(2026, 11, 25, 10, 0)
    assertEquals(now, AppletBridge.targetTime(now, -5))
  }

  @Test
  fun targetTime_rounds_up_when_seconds_remain() {
    val now = LocalDateTime.of(2026, 11, 25, 10, 0, 30)
    assertEquals(LocalDateTime.of(2026, 11, 25, 10, 3), AppletBridge.targetTime(now, 2))
  }

  @Test
  fun targetTime_keeps_exact_minute() {
    val now = LocalDateTime.of(2026, 11, 25, 10, 0, 0)
    assertEquals(LocalDateTime.of(2026, 11, 25, 10, 2), AppletBridge.targetTime(now, 2))
  }

  @Test
  fun targetTime_clamps_large_delay_to_max() {
    val now = LocalDateTime.of(2026, 11, 25, 10, 0)
    assertEquals(
      LocalDateTime.of(2026, 12, 25, 10, 0),
      AppletBridge.targetTime(now, Int.MAX_VALUE),
    )
  }

  @Test
  fun appletNameFromSource_reads_applet_keyword() {
    val source = "applet demo_panel\ncommand run\n  log hi\nend\n"
    assertEquals("demo_panel", AppletBridge.appletNameFromSource(source))
  }

  @Test
  fun appletNameFromSource_accepts_legacy_module_keyword_and_skips_comments() {
    val source = "# comment\n\nmodule legacy_name\ncommand run\n  log hi\nend\n"
    assertEquals("legacy_name", AppletBridge.appletNameFromSource(source))
  }

  @Test
  fun appletNameFromSource_returns_null_without_keyword() {
    assertNull(AppletBridge.appletNameFromSource("command run\n  log hi\nend\n"))
  }

  @Test
  fun formatRunResult_includes_output_lines() {
    val res =
      AppletBridge.formatRunResult(
        "a",
        "go",
        AppletCallResult(ok = true, lines = listOf("line1", "line2"), error = null),
      )
    assertTrue(res.startsWith("succeeded: applet 'a' command 'go' ran headlessly"))
    assertTrue(res.contains("output:\nline1\nline2"))
  }

  @Test
  fun formatRunResult_reports_failure_error() {
    val res =
      AppletBridge.formatRunResult(
        "a",
        "go",
        AppletCallResult(ok = false, lines = emptyList(), error = "applet not found: a"),
      )
    assertEquals("failed: applet not found: a", res)
  }

  @Test
  fun formatInstallResult_lists_installer_lines() {
    val res =
      AppletBridge.formatInstallResult(
        AppletCallResult(ok = true, lines = listOf("published applet demo: 1 commands"), error = null)
      )
    assertTrue(res.contains("published applet demo"))
  }
}
