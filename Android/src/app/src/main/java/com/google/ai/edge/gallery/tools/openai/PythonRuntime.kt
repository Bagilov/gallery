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
 * A runtime that executes a Python test harness and returns the sandbox-style JSON envelope
 * (`{result}` with captured stdout, or `{error}`). Implementations differ in where Python runs:
 * the built-in Skulpt WebView, an external Termux, or an embedded native CPython (Chaquopy).
 */
interface PythonRuntime {
  val name: String
  val description: String

  /** Whether this runtime can execute right now (installed/granted/bundled). */
  fun isAvailable(): Boolean

  suspend fun run(harness: String): String
}

/** Canonical runtime identifiers and the selection policy used by the self-improvement tool. */
object PythonRuntimeNames {
  const val WEBVIEW = "webview"
  const val TERMUX = "termux"
  const val CHAQUOPY = "chaquopy"
  const val AUTO = "auto"

  /** Normalizes a user/model-supplied runtime label. */
  fun normalize(runtime: String): String =
    when (runtime.trim().lowercase()) {
      "termux" -> TERMUX
      "chaquopy", "native", "cpython" -> CHAQUOPY
      "webview", "skulpt", "builtin", "built-in" -> WEBVIEW
      else -> AUTO
    }

  /**
   * Picks an explicitly requested runtime only when it is available; an unavailable explicit choice
   * returns null (the caller surfaces an error) rather than silently substituting another runtime,
   * so the recorded runtime never lies about where code ran. `auto` falls back to the first
   * available runtime in [runtimes] (ordered by preference). Returns null when none is available.
   */
  fun resolve(preferred: String, runtimes: List<PythonRuntime>): PythonRuntime? {
    val want = normalize(preferred)
    if (want != AUTO) {
      val match = runtimes.firstOrNull { it.name == want }
      return if (match != null && match.isAvailable()) match else null
    }
    return runtimes.firstOrNull { it.isAvailable() }
  }
}
