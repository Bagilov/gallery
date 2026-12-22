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

/**
 * Built-in Python runtime backed by Skulpt running in the isolated Python WebView. Always bundled
 * (no user setup), executes pure Python 3 with a limited standard library and no C extensions —
 * ideal for algorithmic function modules and their tests. [runPython] sends the harness to the
 * WebView and returns its `{result}`/`{error}` envelope.
 */
class WebViewPythonRuntime(private val runPython: suspend (String) -> String) : PythonRuntime {
  override val name: String = PythonRuntimeNames.WEBVIEW
  override val description: String =
    "Built-in Skulpt (Python 3 in a WebView). No setup; pure Python, limited stdlib, no C extensions."

  override fun isAvailable(): Boolean = true

  override suspend fun run(harness: String): String = runPython(harness)
}
