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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxPythonRunnerTest {
  private val moshi = Moshi.Builder().build()

  private fun report(passed: Int, total: Int): String {
    val results = (0 until total).map { TestResult(name = "t$it", pass = it < passed) }
    return moshi.adapter(TestReport::class.java).toJson(TestReport(total, passed, results))
  }

  @Test
  fun extract_report_picks_last_json_line() {
    val stdout = "loading module\ndebug noise\n${report(2, 3)}\n"
    assertEquals(report(2, 3), TermuxPythonRunner.extractReport(stdout))
  }

  @Test
  fun extract_report_falls_back_to_trimmed_stdout() {
    assertEquals("no json here", TermuxPythonRunner.extractReport("  no json here  "))
  }

  @Test
  fun envelope_success_wraps_report_and_parses_to_fitness() {
    val envelope = TermuxPythonRunner.envelopeFor(report(3, 3), "", 0, "")
    val fitness = SelfImprovementEngine.parseFitness(envelope)
    assertEquals(3, fitness.total)
    assertTrue(fitness.allPass)
  }

  @Test
  fun envelope_internal_error_becomes_error() {
    val envelope = TermuxPythonRunner.envelopeFor("", "", -1, "permission denied")
    val fitness = SelfImprovementEngine.parseFitness(envelope)
    assertEquals(0, fitness.total)
    assertEquals(listOf("permission denied"), fitness.errors)
  }

  @Test
  fun envelope_nonzero_exit_becomes_error_with_stderr() {
    val envelope = TermuxPythonRunner.envelopeFor("", "Traceback: boom", 1, "")
    val fitness = SelfImprovementEngine.parseFitness(envelope)
    assertEquals(0, fitness.total)
    assertTrue(fitness.errors.single().contains("python exited 1"))
    assertTrue(fitness.errors.single().contains("boom"))
  }

  @Test
  fun execution_ids_are_unique() {
    val a = TermuxPythonRunner.nextId()
    val b = TermuxPythonRunner.nextId()
    assertTrue(a != b)
  }
}
