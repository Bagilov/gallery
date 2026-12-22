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
 * Language-aware test-harness composition for self-improvement.
 *
 * A harness wraps a candidate module and a user-authored test spec, runs every named test in
 * isolation, and prints a single JSON report `{total, passed, results:[{name, pass, error}]}` as the
 * final stdout line. JavaScript harnesses run in the on-device WebView sandbox; Python harnesses run
 * in Termux. Both expose the same `test`/`eq` helpers so a fitness function reads identically across
 * languages. This object is pure (no Android dependencies) and unit-testable.
 */
object SelfImproveHarness {
  const val LANGUAGE_JS = "javascript"
  const val LANGUAGE_PY = "python"

  /** Normalizes a user/model-supplied language label to a canonical identifier. */
  fun normalize(language: String): String =
    when (language.trim().lowercase()) {
      "py", "python", "python3" -> LANGUAGE_PY
      else -> LANGUAGE_JS
    }

  /** File extension used for workspace artifacts of [language]. */
  fun ext(language: String): String = if (normalize(language) == LANGUAGE_PY) "py" else "js"

  /** Builds the in-runtime test harness wrapping [module] and its [tests] for [language]. */
  fun compose(module: String, tests: String, language: String): String =
    if (normalize(language) == LANGUAGE_PY) python(module, tests) else javascript(module, tests)

  private fun javascript(module: String, tests: String): String =
    "const __results = [];\n" +
      "function test(name, fn) { try { fn(); __results.push({name: name, pass: true}); } " +
      "catch (e) { __results.push({name: name, pass: false, error: String(e && e.message ? e.message : e)}); } }\n" +
      "function assert(cond, msg) { if (!cond) throw new Error(msg || 'assertion failed'); }\n" +
      "function eq(a, b, msg) { if (JSON.stringify(a) !== JSON.stringify(b)) " +
      "throw new Error((msg || 'not equal') + ': ' + JSON.stringify(a) + ' !== ' + JSON.stringify(b)); }\n" +
      module +
      "\n" +
      tests +
      "\nreturn JSON.stringify({total: __results.length, " +
      "passed: __results.filter(function(r){return r.pass;}).length, results: __results});"

  private fun python(module: String, tests: String): String =
    """
    |__results = []
    |def test(name, fn):
    |    try:
    |        fn()
    |        __results.append({"name": name, "pass": True})
    |    except Exception as __e:
    |        __results.append({"name": name, "pass": False, "error": str(__e)})
    |def eq(a, b, msg="not equal"):
    |    if a != b:
    |        raise AssertionError(str(msg) + ": " + repr(a) + " != " + repr(b))
    |def check(cond, msg="assertion failed"):
    |    if not cond:
    |        raise AssertionError(msg)
    |def __esc(s):
    |    s = str(s).replace("\\", "\\\\").replace('"', '\\"')
    |    __out = []
    |    for __ch in s:
    |        __o = ord(__ch)
    |        if __ch == "\n":
    |            __out.append("\\n")
    |        elif __ch == "\r":
    |            __out.append("\\r")
    |        elif __ch == "\t":
    |            __out.append("\\t")
    |        elif __o < 32:
    |            __out.append("\\u%04x" % __o)
    |        else:
    |            __out.append(__ch)
    |    return '"' + "".join(__out) + '"'
    |def __dump(r):
    |    p = ['"name": ' + __esc(r["name"]), '"pass": ' + ("true" if r["pass"] else "false")]
    |    if r.get("error") is not None:
    |        p.append('"error": ' + __esc(r["error"]))
    |    return "{" + ", ".join(p) + "}"
    |$module
    |$tests
    |print('{"total": ' + str(len(__results)) + ', "passed": ' + str(sum(1 for __r in __results if __r["pass"])) + ', "results": [' + ", ".join(__dump(__r) for __r in __results) + ']}')
    """
      .trimMargin()
}
