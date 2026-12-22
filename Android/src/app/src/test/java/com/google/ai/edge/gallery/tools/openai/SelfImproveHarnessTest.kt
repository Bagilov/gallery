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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfImproveHarnessTest {
  @Test
  fun normalize_maps_python_aliases() {
    assertEquals("python", SelfImproveHarness.normalize("py"))
    assertEquals("python", SelfImproveHarness.normalize("Python"))
    assertEquals("python", SelfImproveHarness.normalize(" python3 "))
  }

  @Test
  fun normalize_defaults_to_javascript() {
    assertEquals("javascript", SelfImproveHarness.normalize("js"))
    assertEquals("javascript", SelfImproveHarness.normalize("javascript"))
    assertEquals("javascript", SelfImproveHarness.normalize(""))
    assertEquals("javascript", SelfImproveHarness.normalize("rust"))
  }

  @Test
  fun ext_follows_language() {
    assertEquals("py", SelfImproveHarness.ext("python"))
    assertEquals("js", SelfImproveHarness.ext("javascript"))
    assertEquals("js", SelfImproveHarness.ext(""))
  }

  @Test
  fun python_harness_embeds_module_tests_and_report() {
    val module = "def add(a, b):\n    return a + b"
    val tests = "test('t0', lambda: eq(add(2, 3), 5))"
    val harness = SelfImproveHarness.compose(module, tests, "python")
    assertTrue(harness.contains("def test"))
    assertTrue(harness.contains("def eq"))
    assertTrue(harness.contains("def __dump"))
    assertTrue(harness.contains(module))
    assertTrue(harness.contains(tests))
    assertTrue(harness.contains("print("))
    assertFalse(harness.contains("import json"))
    assertFalse(harness.contains("return JSON.stringify"))
  }

  @Test
  fun javascript_harness_is_default() {
    val harness = SelfImproveHarness.compose("var x = 1;", "test('t', function(){});", "js")
    assertTrue(harness.contains("function test"))
    assertTrue(harness.contains("return JSON.stringify"))
    assertFalse(harness.contains("import json"))
  }
}
