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
 * Self-contained in-app Python runtime: Pyodide (CPython compiled to WebAssembly) running in an
 * isolated WebView, loaded from the Pyodide CDN with its base URL so wasm/stdlib/micropip load
 * same-origin. No external app (Termux) is required; packages are installed with micropip from
 * PyPI at runtime. Files written by Python live in the Pyodide virtual FS for the app session.
 */
object PyodideRuntime {
  const val BASE_URL = "https://cdn.jsdelivr.net/pyodide/v0.27.2/full/"
  const val ASSET_NAME = "pyodide_sandbox.html"
  const val PAGE_URL = "file:///android_asset/$ASSET_NAME"
  const val OPERATION_RUN = "run"
  const val OPERATION_PIP = "pip"
  const val OPERATION_INFO = "info"
  private const val MAX_OUTPUT_CHARS = 8_000
  private const val MAX_CODE_CHARS = 64_000
  private const val MAX_PACKAGES_CHARS = 2_000
  // pip requirement specifier characters only (no quotes/semicolons/pipes).
  private val PACKAGES_RE = Regex("^[A-Za-z0-9._+\\-=\\[\\]<>!,~ ]+$")

  /** Pure validation of a `pip install` package specifier list; null when valid. */
  internal fun validatePackages(packages: String): String? =
    when {
      packages.isBlank() -> "packages is empty"
      packages.length > MAX_PACKAGES_CHARS -> "packages too long"
      !PACKAGES_RE.matches(packages) ->
        "packages may only contain package names, versions and extras"
      else -> null
    }

  /** Pure validation of python code input; null when valid. */
  internal fun validateCode(code: String): String? =
    when {
      code.isBlank() -> "code is empty"
      code.length > MAX_CODE_CHARS -> "code too long (${code.length} > $MAX_CODE_CHARS chars)"
      else -> null
    }

  /** Splits a valid package specifier list into individual requirements for micropip. */
  internal fun splitPackages(packages: String): List<String> =
    packages.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

  /** Caps captured output to the last [MAX_OUTPUT_CHARS] characters. */
  internal fun capOutput(output: String): String =
    if (output.length <= MAX_OUTPUT_CHARS) output else output.takeLast(MAX_OUTPUT_CHARS)
}
