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

import com.squareup.moshi.Moshi
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SelfImprovementEngineTest {
  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var root: File
  private lateinit var engine: SelfImprovementEngine
  private val moshi = Moshi.Builder().build()

  private val good = "function add(a,b){return a+b;} // GOOD"
  private val partial = "function add(a,b){return a-b;} // PARTIAL"
  private val bad = "function add(a,b){return 0;} // BAD"
  private val tests = "test('t0', () => eq(add(2,3),5));"

  private fun envelope(passed: Int, total: Int): String {
    val results = (0 until total).map { TestResult(name = "t$it", pass = it < passed) }
    val reportJson =
      moshi.adapter(TestReport::class.java).toJson(TestReport(total, passed, results))
    return moshi.adapter(SandboxOutcome::class.java).toJson(SandboxOutcome(result = reportJson))
  }

  @Before
  fun setUp() {
    root = tempFolder.newFolder("sandbox")
    engine =
      SelfImprovementEngine(root) { _, _, code ->
        val passed =
          when {
            code.contains("GOOD") -> 3
            code.contains("PARTIAL") -> 1
            else -> 0
          }
        envelope(passed, 3)
      }
  }

  private fun writeTarget(name: String, content: String): String {
    File(root, name).writeText(content)
    return name
  }

  @Test
  fun clone_snapshots_target_into_virtual_copy() {
    val target = writeTarget("math.js", good)
    val meta = engine.clone(target, "math")
    val ws = File(root, "self_improve/math")
    assertEquals(good, File(ws, "candidate.js").readText())
    assertEquals(good, File(ws, "best.js").readText())
    assertEquals(good, File(ws, "original.js").readText())
    assertEquals("math.js", meta.target)
    assertEquals(good, File(root, target).readText())
  }

  @Test
  fun clone_rejects_path_escape() {
    writeTarget("math.js", good)
    assertThrows(SecurityException::class.java) { engine.clone("../evil.js", "x") }
  }

  @Test
  fun clone_rejects_missing_target() {
    assertThrows(IllegalArgumentException::class.java) { engine.clone("nope.js", "x") }
  }

  @Test
  fun clone_rejects_duplicate_workspace() {
    val target = writeTarget("math.js", good)
    engine.clone(target, "math")
    assertThrows(IllegalArgumentException::class.java) { engine.clone(target, "math") }
  }

  @Test
  fun evaluate_requires_tests() {
    engine.clone(writeTarget("math.js", good), "math")
    assertThrows(IllegalArgumentException::class.java) { runBlocking { engine.evaluate("math") } }
  }

  @Test
  fun evaluate_records_baseline_and_best() {
    engine.clone(writeTarget("math.js", good), "math")
    engine.setTests("math", tests)
    val fitness = runBlocking { engine.evaluate("math") }
    assertEquals(3, fitness.passed)
    assertTrue(fitness.allPass)
    val meta = engine.status("math")
    assertEquals(1.0, meta.baselineScore, 0.0001)
    assertEquals(1.0, meta.bestScore, 0.0001)
    assertEquals(1, meta.iteration)
  }

  @Test
  fun evaluate_keeps_best_on_regression() {
    engine.clone(writeTarget("math.js", good), "math")
    engine.setTests("math", tests)
    runBlocking { engine.evaluate("math") }
    engine.propose("math", partial)
    val fitness = runBlocking { engine.evaluate("math") }
    assertEquals(1, fitness.passed)
    val meta = engine.status("math")
    assertEquals(1.0, meta.bestScore, 0.0001)
    assertTrue(File(root, "self_improve/math/best.js").readText().contains("GOOD"))
  }

  @Test
  fun improve_accepts_better_and_stops_at_all_pass() {
    engine.clone(writeTarget("math.js", bad), "math")
    engine.setTests("math", tests)
    val meta = runBlocking { engine.improve("math", listOf(partial, good, bad), 5) }
    assertEquals(3, meta.bestPassed)
    assertEquals(1.0, meta.bestScore, 0.0001)
    assertTrue(File(root, "self_improve/math/best.js").readText().contains("GOOD"))
    assertEquals(3, meta.iteration)
  }

  @Test
  fun improve_reverts_rejected_candidate_to_best() {
    engine.clone(writeTarget("math.js", good), "math")
    engine.setTests("math", tests)
    runBlocking { engine.improve("math", listOf(bad, partial), 5) }
    val ws = File(root, "self_improve/math")
    assertEquals(File(ws, "best.js").readText(), File(ws, "candidate.js").readText())
    assertTrue(File(ws, "candidate.js").readText().contains("GOOD"))
  }

  @Test
  fun improve_respects_max_iterations() {
    engine.clone(writeTarget("math.js", bad), "math")
    engine.setTests("math", tests)
    val meta = runBlocking { engine.improve("math", listOf(bad, bad, bad, good), 2) }
    assertEquals(3, meta.iteration)
    assertEquals(0, meta.bestPassed)
  }

  @Test
  fun promote_adopts_best_passing_version() {
    val target = writeTarget("math.js", bad)
    engine.clone(target, "math")
    engine.setTests("math", tests)
    engine.propose("math", good)
    runBlocking { engine.evaluate("math") }
    val meta = engine.promote("math")
    assertTrue(meta.promoted)
    assertEquals(good, File(root, target).readText())
  }

  @Test
  fun promote_refused_when_best_fails_tests() {
    val target = writeTarget("math.js", bad)
    engine.clone(target, "math")
    engine.setTests("math", tests)
    engine.propose("math", partial)
    runBlocking { engine.evaluate("math") }
    assertThrows(IllegalArgumentException::class.java) { engine.promote("math") }
    assertEquals(bad, File(root, target).readText())
  }

  @Test
  fun rollback_restores_original_snapshot() {
    val original = "function add(a,b){return a+b;} // ORIGINAL"
    val target = writeTarget("math.js", original)
    engine.clone(target, "math")
    engine.setTests("math", tests)
    engine.propose("math", good)
    runBlocking { engine.evaluate("math") }
    engine.promote("math")
    assertEquals(good, File(root, target).readText())
    val meta = engine.rollback("math")
    assertFalse(meta.promoted)
    assertEquals(original, File(root, target).readText())
  }

  @Test
  fun parse_fitness_reads_report() {
    val fitness = SelfImprovementEngine.parseFitness(envelope(2, 3))
    assertEquals(3, fitness.total)
    assertEquals(2, fitness.passed)
    assertEquals(1, fitness.errors.size)
    assertFalse(fitness.allPass)
  }

  @Test
  fun parse_fitness_handles_error_envelope() {
    val raw = moshi.adapter(SandboxOutcome::class.java).toJson(SandboxOutcome(error = "boom"))
    val fitness = SelfImprovementEngine.parseFitness(raw)
    assertEquals(0, fitness.total)
    assertEquals(listOf("boom"), fitness.errors)
  }

  @Test
  fun parse_fitness_strips_console_suffix() {
    val reportJson = moshi.adapter(TestReport::class.java).toJson(TestReport(1, 1, emptyList()))
    val raw =
      moshi
        .adapter(SandboxOutcome::class.java)
        .toJson(SandboxOutcome(result = "$reportJson\n[console] debug line"))
    val fitness = SelfImprovementEngine.parseFitness(raw)
    assertEquals(1, fitness.passed)
    assertTrue(fitness.allPass)
  }

  @Test
  fun compose_harness_embeds_module_and_tests() {
    val harness = SelfImprovementEngine.composeHarness(good, tests)
    assertTrue(harness.contains(good))
    assertTrue(harness.contains(tests))
    assertTrue(harness.contains("function test"))
    assertTrue(harness.contains("return JSON.stringify"))
  }

  @Test
  fun clone_python_uses_py_artifacts_and_records_language() {
    val target = writeTarget("math.py", "def add(a,b):\n    return a+b # GOOD")
    val meta = engine.clone(target, "pymath", "python")
    val ws = File(root, "self_improve/pymath")
    assertEquals("python", meta.language)
    assertTrue(File(ws, "candidate.py").exists())
    assertTrue(File(ws, "best.py").exists())
    assertTrue(File(ws, "original.py").exists())
    assertFalse(File(ws, "candidate.js").exists())
  }

  @Test
  fun evaluate_python_runs_python_harness() {
    var seenLanguage = ""
    var seenHarness = ""
    val pyEngine =
      SelfImprovementEngine(root) { language, _, harness ->
        seenLanguage = language
        seenHarness = harness
        envelope(3, 3)
      }
    pyEngine.clone(writeTarget("m.py", "def add(a,b):\n    return a+b # GOOD"), "py", "py")
    pyEngine.setTests("py", "test('t0', lambda: eq(add(2,3),5))")
    val fitness = runBlocking { pyEngine.evaluate("py") }
    assertTrue(fitness.allPass)
    assertEquals("python", seenLanguage)
    assertTrue(seenHarness.contains("def test"))
    assertTrue(seenHarness.contains("def __dump"))
  }

  @Test
  fun promote_python_writes_py_target() {
    val target = writeTarget("m.py", "def add(a,b):\n    return 0 # BAD")
    engine.clone(target, "py", "python")
    engine.setTests("py", "test('t0', lambda: eq(add(2,3),5))")
    engine.propose("py", "def add(a,b):\n    return a+b # GOOD")
    runBlocking { engine.evaluate("py") }
    val meta = engine.promote("py")
    assertTrue(meta.promoted)
    assertTrue(File(root, target).readText().contains("GOOD"))
  }

  @Test
  fun clone_records_runtime_and_passes_it_to_runner() {
    var seenRuntime = ""
    val rtEngine =
      SelfImprovementEngine(root) { _, runtime, _ ->
        seenRuntime = runtime
        envelope(3, 3)
      }
    val meta = rtEngine.clone(writeTarget("m.py", "x = 1 # GOOD"), "rt", "python", "termux")
    assertEquals("termux", meta.runtime)
    rtEngine.setTests("rt", "test('t', lambda: eq(1, 1))")
    runBlocking { rtEngine.evaluate("rt") }
    assertEquals("termux", seenRuntime)
  }

  @Test
  fun set_tests_invalidates_stale_fitness_before_promote() {
    val target = writeTarget("math.js", good)
    engine.clone(target, "math")
    engine.setTests("math", tests)
    runBlocking { engine.evaluate("math") }
    assertEquals(3, engine.status("math").bestTotal)
    engine.setTests("math", "test('t1', () => eq(add(2,3),6));")
    assertEquals(0, engine.status("math").bestTotal)
    assertThrows(IllegalArgumentException::class.java) { engine.promote("math") }
    assertEquals(good, File(root, target).readText())
  }

  @Test
  fun set_tests_with_same_content_keeps_fitness() {
    val target = writeTarget("math.js", good)
    engine.clone(target, "math")
    engine.setTests("math", tests)
    runBlocking { engine.evaluate("math") }
    engine.setTests("math", tests)
    assertEquals(3, engine.status("math").bestTotal)
    assertTrue(engine.promote("math").promoted)
  }

  @Test
  fun baseline_measured_from_original_after_propose() {
    engine.clone(writeTarget("math.js", good), "math")
    engine.propose("math", bad)
    engine.setTests("math", tests)
    val fitness = runBlocking { engine.evaluate("math") }
    assertEquals(0, fitness.passed)
    assertEquals(1.0, engine.status("math").baselineScore, 0.0001)
  }

  @Test
  fun evaluate_does_not_poison_best_on_runtime_error() {
    val errorEngine =
      SelfImprovementEngine(root) { _, _, _ ->
        moshi.adapter(SandboxOutcome::class.java).toJson(SandboxOutcome(error = "boom"))
      }
    errorEngine.clone(writeTarget("math.js", good), "err")
    errorEngine.setTests("err", tests)
    val fitness = runBlocking { errorEngine.evaluate("err") }
    assertEquals(0, fitness.total)
    val meta = errorEngine.status("err")
    assertEquals(0, meta.bestTotal)
    assertEquals(-1.0, meta.bestScore, 0.0001)
    assertEquals(good, File(root, "self_improve/err/best.js").readText())
  }

  @Test
  fun improve_with_empty_candidates_returns_baseline() {
    engine.clone(writeTarget("math.js", good), "math")
    engine.setTests("math", tests)
    val meta = runBlocking { engine.improve("math", emptyList(), 5) }
    assertEquals(1.0, meta.baselineScore, 0.0001)
    assertEquals(1, meta.iteration)
  }

  @Test
  fun parse_fitness_handles_noisy_python_stdout() {
    val reportJson = moshi.adapter(TestReport::class.java).toJson(TestReport(2, 2, emptyList()))
    val raw =
      moshi
        .adapter(SandboxOutcome::class.java)
        .toJson(SandboxOutcome(result = "debug noise\nmore noise\n$reportJson"))
    val fitness = SelfImprovementEngine.parseFitness(raw)
    assertEquals(2, fitness.passed)
    assertTrue(fitness.allPass)
  }

  @Test
  fun parse_fitness_synthesizes_error_when_results_missing() {
    val reportJson = moshi.adapter(TestReport::class.java).toJson(TestReport(3, 1, emptyList()))
    val raw = moshi.adapter(SandboxOutcome::class.java).toJson(SandboxOutcome(result = reportJson))
    val fitness = SelfImprovementEngine.parseFitness(raw)
    assertEquals(3, fitness.total)
    assertEquals(1, fitness.passed)
    assertTrue(fitness.errors.isNotEmpty())
  }

  @Test
  fun compose_python_escapes_control_chars() {
    val harness =
      SelfImproveHarness.compose("def f():\n    return 1", "test('t', lambda: eq(f(),1))", "python")
    assertTrue(harness.contains("def __esc"))
    assertTrue(harness.contains("__o < 32"))
    assertTrue(harness.contains("u%04x"))
  }
}
