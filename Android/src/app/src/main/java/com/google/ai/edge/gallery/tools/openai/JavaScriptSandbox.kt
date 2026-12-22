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

import android.net.Uri

/**
 * The hidden-WebView page used by the `code_interpreter` tool. It runs in a dedicated WebView with
 * no JavaScript bridge and no file access, separate from the WebView that runs JS skills.
 *
 * The page exposes `window.__runSandbox(code)`, which evaluates the code synchronously and returns
 * a plain object `{result}` or `{error}`; the host reads it through `evaluateJavascript`'s value
 * callback, so no `@JavascriptInterface` is exposed to the executed code. Execution must be
 * synchronous: `evaluateJavascript` does not await a Promise, so an async function would serialize
 * as `{}` and silently lose the result (matching the synchronous Python runtime).
 */
object JavaScriptSandbox {
  private const val HTML =
    "<!DOCTYPE html><html><body><script>" +
      "window.__runSandbox = (code) => {" +
      "const logs = [];" +
      "const orig = console.log;" +
      "console.log = (...a) => { logs.push(a.map(x => (x !== null && typeof x === 'object') ? JSON.stringify(x) : String(x)).join(' ')); };" +
      "try {" +
      "const value = eval('(function () {\\n' + code + '\\n})()');" +
      "let rendered;" +
      "if (value === undefined) { rendered = ''; }" +
      "else if (typeof value === 'object') { try { rendered = JSON.stringify(value); } catch (e) { rendered = String(value); } }" +
      "else { rendered = String(value); }" +
      "return { result: rendered + (logs.length ? '\\n[console] ' + logs.join('\\n[console] ') : '') };" +
      "} catch (e) {" +
      "return { error: String(e && e.message ? e.message : e) };" +
      "} finally { console.log = orig; }" +
      "};" +
      "</script></body></html>"

  /**
   * The `data:` URL for the sandbox page. Uses [Uri.encode] (percent-encoding, space -> %20):
   * `URLEncoder` would emit `+` for spaces, which data URLs do not decode back to spaces.
   */
  val DATA_URL: String = "data:text/html;charset=utf-8," + Uri.encode(HTML)
}