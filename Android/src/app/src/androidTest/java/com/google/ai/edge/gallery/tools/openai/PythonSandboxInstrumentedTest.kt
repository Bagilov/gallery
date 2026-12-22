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

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies the built-in Python runtime (Skulpt) inside a real Android WebView: loads the bundled
 * asset page, runs a composed self-improvement harness, and checks the JSON fitness report. This
 * exercises the exact path used by [WebViewPythonRuntime] on device, without needing a model.
 */
@RunWith(AndroidJUnit4::class)
class PythonSandboxInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext

  private fun runHarness(module: String, tests: String): JSONObject {
    val harness = SelfImproveHarness.compose(module, tests, SelfImproveHarness.LANGUAGE_PY)
    val latch = CountDownLatch(1)
    val rawRef = AtomicReference<String>("null")
    instrumentation.runOnMainSync {
      val webView = WebView(context)
      webView.settings.javaScriptEnabled = true
      webView.settings.allowFileAccess = false
      webView.webViewClient =
        object : WebViewClient() {
          override fun onPageFinished(view: WebView, url: String) {
            view.evaluateJavascript("window.__runPython(${JSONObject.quote(harness)})") { raw ->
              rawRef.set(raw ?: "null")
              webView.destroy()
              latch.countDown()
            }
          }
        }
      webView.loadUrl(PythonSandbox.ASSET_URL)
    }
    assertTrue("python sandbox timed out", latch.await(40, TimeUnit.SECONDS))
    return JSONObject(rawRef.get())
  }

  private fun report(outcome: JSONObject): JSONObject {
    assertTrue("expected result, got: $outcome", outcome.has("result"))
    return JSONObject(outcome.getString("result").trim())
  }

  @Test
  fun skulpt_runs_passing_python_harness() {
    val outcome =
      runHarness(
        "def mean(xs):\n    return sum(xs) / len(xs)",
        "test('mean simple', lambda: eq(mean([2, 4, 6]), 4))\n" +
          "test('mean single', lambda: eq(mean([7]), 7))",
      )
    val report = report(outcome)
    assertEquals(2, report.getInt("total"))
    assertEquals(2, report.getInt("passed"))
  }

  @Test
  fun skulpt_reports_failing_tests() {
    val outcome =
      runHarness(
        "def mean(xs):\n    return sum(xs)",
        "test('mean simple', lambda: eq(mean([2, 4, 6]), 4))\n" +
          "test('mean single', lambda: eq(mean([7]), 7))",
      )
    val report = report(outcome)
    assertEquals(2, report.getInt("total"))
    assertEquals(1, report.getInt("passed"))
  }

  @Test
  fun skulpt_surfaces_python_errors() {
    val outcome = runHarness("def broken(:\n    pass", "test('x', lambda: check(True))")
    assertTrue("expected error envelope, got: $outcome", outcome.has("error"))
  }
}
