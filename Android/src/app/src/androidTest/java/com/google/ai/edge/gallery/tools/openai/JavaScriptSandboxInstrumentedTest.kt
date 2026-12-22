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
 * Verifies the isolated JavaScript runtime inside a real Android WebView: loads the data-URL page,
 * runs code through `window.__runSandbox`, and checks the JSON envelope. This exercises the exact
 * path used by `code_interpreter` and JS self-improvement on device, without needing a model.
 *
 * Regression guard: `__runSandbox` must be synchronous. `evaluateJavascript` does not await a
 * Promise, so an async implementation serializes as `{}` and silently loses the result.
 */
@RunWith(AndroidJUnit4::class)
class JavaScriptSandboxInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext

  private fun runCode(code: String): JSONObject {
    val latch = CountDownLatch(1)
    val rawRef = AtomicReference<String>("null")
    instrumentation.runOnMainSync {
      val webView = WebView(context)
      webView.settings.javaScriptEnabled = true
      webView.settings.allowFileAccess = false
      webView.webViewClient =
        object : WebViewClient() {
          override fun onPageFinished(view: WebView, url: String) {
            view.evaluateJavascript("window.__runSandbox(${JSONObject.quote(code)})") { raw ->
              rawRef.set(raw ?: "null")
              webView.destroy()
              latch.countDown()
            }
          }
        }
      webView.loadUrl(JavaScriptSandbox.DATA_URL)
    }
    assertTrue("javascript sandbox timed out", latch.await(40, TimeUnit.SECONDS))
    return JSONObject(rawRef.get())
  }

  private fun runHarness(module: String, tests: String): JSONObject {
    val harness = SelfImproveHarness.compose(module, tests, SelfImproveHarness.LANGUAGE_JS)
    val outcome = runCode(harness)
    assertTrue("expected result, got: $outcome", outcome.has("result"))
    return JSONObject(outcome.getString("result").trim())
  }

  @Test
  fun js_sandbox_runs_passing_harness() {
    val report =
      runHarness(
        "function add(a,b){return a+b;}",
        "test('zero', () => eq(add(0,0),0));\ntest('pos', () => eq(add(2,3),5));",
      )
    assertEquals(2, report.getInt("total"))
    assertEquals(2, report.getInt("passed"))
  }

  @Test
  fun js_sandbox_reports_failing_tests() {
    val report =
      runHarness(
        "function add(a,b){return a-b;}",
        "test('zero', () => eq(add(0,0),0));\ntest('pos', () => eq(add(2,3),5));",
      )
    assertEquals(2, report.getInt("total"))
    assertEquals(1, report.getInt("passed"))
  }

  @Test
  fun js_sandbox_returns_value_and_console() {
    val outcome = runCode("console.log('hello'); return 42;")
    assertTrue("expected result, got: $outcome", outcome.has("result"))
    val result = outcome.getString("result")
    assertTrue("missing return value: $result", result.contains("42"))
    assertTrue("missing console output: $result", result.contains("[console] hello"))
  }

  @Test
  fun js_sandbox_surfaces_errors() {
    val outcome = runCode("throw new Error('boom');")
    assertTrue("expected error envelope, got: $outcome", outcome.has("error"))
    assertEquals("boom", outcome.getString("error"))
  }
}
