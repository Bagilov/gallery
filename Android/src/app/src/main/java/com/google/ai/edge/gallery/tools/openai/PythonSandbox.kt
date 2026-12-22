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
 * The asset page backing the built-in Python runtime (Skulpt). Loaded in a dedicated WebView with
 * file access enabled so the sibling `python/skulpt*.js` assets resolve. The page exposes
 * `window.__runPython(code)` returning `{result}` (captured stdout) or `{error}`.
 */
object PythonSandbox {
  const val ASSET_URL = "file:///android_asset/python_sandbox.html"
}
