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

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PythonRuntimeTest {
  private class FakeRuntime(override val name: String, private val available: Boolean) : PythonRuntime {
    override val description: String = "fake"

    override fun isAvailable(): Boolean = available

    override suspend fun run(harness: String): String = harness
  }

  private val webview = FakeRuntime(PythonRuntimeNames.WEBVIEW, true)
  private val termux = FakeRuntime(PythonRuntimeNames.TERMUX, false)
  private val chaquopy = FakeRuntime(PythonRuntimeNames.CHAQUOPY, false)

  @Test
  fun normalize_maps_aliases() {
    assertEquals("termux", PythonRuntimeNames.normalize("Termux"))
    assertEquals("chaquopy", PythonRuntimeNames.normalize("native"))
    assertEquals("webview", PythonRuntimeNames.normalize("skulpt"))
    assertEquals("auto", PythonRuntimeNames.normalize(""))
    assertEquals("auto", PythonRuntimeNames.normalize("unknown"))
  }

  @Test
  fun resolve_picks_preferred_when_available() {
    val selected = PythonRuntimeNames.resolve("webview", listOf(webview, termux, chaquopy))
    assertEquals(webview, selected)
  }

  @Test
  fun resolve_returns_null_when_explicit_runtime_unavailable() {
    assertNull(PythonRuntimeNames.resolve("termux", listOf(webview, termux, chaquopy)))
    assertNull(PythonRuntimeNames.resolve("chaquopy", listOf(webview, termux, chaquopy)))
  }

  @Test
  fun resolve_auto_falls_back_to_first_available() {
    val selected = PythonRuntimeNames.resolve("auto", listOf(webview, termux, chaquopy))
    assertEquals(webview, selected)
  }

  @Test
  fun resolve_auto_picks_first_available() {
    val selected = PythonRuntimeNames.resolve("auto", listOf(termux, webview, chaquopy))
    assertEquals(webview, selected)
  }

  @Test
  fun resolve_returns_null_when_none_available() {
    assertNull(PythonRuntimeNames.resolve("auto", listOf(termux, chaquopy)))
  }

  @Test
  fun chaquopy_is_unavailable_without_plugin() {
    assertFalse(ChaquopyPythonRuntime().isAvailable())
  }

  @Test
  fun webview_is_available_and_delegates() {
    val runtime = WebViewPythonRuntime { harness -> "ran:$harness" }
    assertTrue(runtime.isAvailable())
    assertEquals("ran:code", runBlocking { runtime.run("code") })
  }
}
