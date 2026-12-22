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

import com.google.ai.edge.gallery.intents.resolveWithinRoot
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import java.io.File

/** Outcome of one test-suite run against a virtual copy. */
data class Fitness(val total: Int, val passed: Int, val errors: List<String>) {
  val score: Double
    get() = if (total == 0) 0.0 else passed.toDouble() / total

  val allPass: Boolean
    get() = total > 0 && passed == total
}

/** Persisted state of one self-improvement workspace. */
@JsonClass(generateAdapter = true)
data class SelfImproveMeta(
  val id: String,
  val target: String,
  val language: String = SelfImproveHarness.LANGUAGE_JS,
  val runtime: String = PythonRuntimeNames.AUTO,
  val iteration: Int = 0,
  val baselineScore: Double = -1.0,
  val bestScore: Double = -1.0,
  val bestPassed: Int = 0,
  val bestTotal: Int = 0,
  val promoted: Boolean = false,
  val history: List<String> = emptyList(),
)

/** Raw envelope returned by the JS sandbox runtime. */
@JsonClass(generateAdapter = true)
data class SandboxOutcome(val result: String? = null, val error: String? = null)

/** Structured report produced by the in-sandbox test harness. */
@JsonClass(generateAdapter = true)
data class TestReport(
  val total: Int = 0,
  val passed: Int = 0,
  val results: List<TestResult> = emptyList(),
)

/** A single named test case result. */
@JsonClass(generateAdapter = true)
data class TestResult(val name: String = "", val pass: Boolean = false, val error: String? = null)

/**
 * Recursive self-improvement over a sandboxed JavaScript artifact through an isolated virtual copy.
 *
 * The live artifact is never mutated while iterating: [clone] snapshots it into a workspace under
 * `self_improve/<id>/`, candidates are written to `candidate.js`, and a user-authored `tests.js`
 * acts as the fitness function. [evaluate] runs the tests in the JS sandbox and keeps the best
 * passing version in `best.js`. [improve] drives the recursive loop over a batch of candidates,
 * accepting only versions that score strictly better, and [promote] copies the best version back
 * over the original — gated on all tests passing. [rollback] restores the original snapshot.
 *
 * All paths are confined to [root]; [runCode] executes a harness for a given language and returns
 * the runtime's raw JSON envelope (`{result}` or `{error}`), so the engine itself stays pure and
 * unit-testable with a fake runner. JavaScript runs in the WebView sandbox, Python in Termux.
 */
class SelfImprovementEngine(
  private val root: File,
  private val runCode: suspend (language: String, runtime: String, harness: String) -> String,
) {
  private val moshi: Moshi = Moshi.Builder().build()
  private val metaAdapter = moshi.adapter(SelfImproveMeta::class.java)
  private val outcomeAdapter = moshi.adapter(SandboxOutcome::class.java)
  private val reportAdapter = moshi.adapter(TestReport::class.java)

  private fun workspace(id: String): File {
    require(id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "invalid workspace id: $id" }
    return File(root, "self_improve/$id")
  }

  private fun artifact(ws: File, base: String, language: String): File =
    File(ws, "$base.${SelfImproveHarness.ext(language)}")

  private fun readMeta(id: String): SelfImproveMeta {
    val file = File(workspace(id), "meta.json")
    require(file.exists()) { "unknown workspace: $id (call clone first)" }
    return metaAdapter.fromJson(file.readText()) ?: error("corrupt meta for $id")
  }

  private fun writeMeta(meta: SelfImproveMeta) {
    File(workspace(meta.id), "meta.json").writeText(metaAdapter.toJson(meta))
  }

  /** Snapshots [target] (sandbox-relative) into a new virtual-copy workspace for [language]. */
  fun clone(
    target: String,
    id: String,
    language: String = SelfImproveHarness.LANGUAGE_JS,
    runtime: String = PythonRuntimeNames.AUTO,
  ): SelfImproveMeta {
    val source = resolveWithinRoot(root, target)
    require(source.exists() && source.isFile) { "target is not a file: $target" }
    val ws = workspace(id)
    require(!ws.exists()) { "workspace already exists: $id" }
    ws.mkdirs()
    val lang = SelfImproveHarness.normalize(language)
    val text = source.readText()
    artifact(ws, "candidate", lang).writeText(text)
    artifact(ws, "best", lang).writeText(text)
    artifact(ws, "original", lang).writeText(text)
    artifact(ws, "tests", lang).writeText("")
    val meta =
      SelfImproveMeta(
        id = id,
        target = target,
        language = lang,
        runtime = PythonRuntimeNames.normalize(runtime),
      )
    writeMeta(meta)
    return meta
  }

  /** Writes the fitness function (a test spec using `test`/`eq`/`assert`) into the workspace. */
  fun setTests(id: String, code: String) {
    val meta = readMeta(id)
    val testsFile = artifact(workspace(id), "tests", meta.language)
    val changed = testsFile.readText() != code
    testsFile.writeText(code)
    // Changing the tests invalidates recorded scores: best/baseline describe the old suite, so
    // promote must not trust them until the new suite is re-evaluated.
    if (changed) {
      writeMeta(meta.copy(baselineScore = -1.0, bestScore = -1.0, bestPassed = 0, bestTotal = 0))
    }
  }

  /** Writes a candidate improvement into the virtual copy without touching the live artifact. */
  fun propose(id: String, code: String) {
    val meta = readMeta(id)
    artifact(workspace(id), "candidate", meta.language).writeText(code)
  }

  /** Runs the test suite against the current virtual copy and records the best passing version. */
  suspend fun evaluate(id: String): Fitness {
    val meta = readMeta(id)
    val ws = workspace(id)
    val module = artifact(ws, "candidate", meta.language).readText()
    val tests = artifact(ws, "tests", meta.language).readText()
    require(tests.isNotBlank()) { "no tests defined for $id (call set_tests first)" }
    val harness = SelfImproveHarness.compose(module, tests, meta.language)
    val fitness = parseFitness(runCode(meta.language, meta.runtime, harness))
    // Baseline is the original artifact's score, not the current candidate's (a candidate may have
    // been proposed before the first evaluate). Reuse the candidate score only when they coincide.
    val original = artifact(ws, "original", meta.language).readText()
    val baseline =
      when {
        meta.baselineScore >= 0 -> meta.baselineScore
        module == original -> fitness.score
        else ->
          parseFitness(
              runCode(
                meta.language,
                meta.runtime,
                SelfImproveHarness.compose(original, tests, meta.language),
              )
            )
            .score
      }
    // A run that produced no tests (runtime error) must not overwrite the best version.
    val improved = fitness.total > 0 && fitness.score > meta.bestScore
    val updated =
      meta.copy(
        iteration = meta.iteration + 1,
        baselineScore = baseline,
        bestScore = if (improved) fitness.score else meta.bestScore,
        bestPassed = if (improved) fitness.passed else meta.bestPassed,
        bestTotal = if (improved) fitness.total else meta.bestTotal,
        history = meta.history + "iter ${meta.iteration + 1}: ${fitness.passed}/${fitness.total}",
      )
    if (improved) artifact(ws, "best", meta.language).writeText(module)
    writeMeta(updated)
    return fitness
  }

  /**
   * Recursive improvement loop: measures a baseline, then tries each candidate (up to
   * [maxIterations]), keeping only strictly better versions and stopping early once all tests pass.
   */
  suspend fun improve(id: String, candidates: List<String>, maxIterations: Int): SelfImproveMeta {
    var meta = readMeta(id)
    val ws = workspace(id)
    if (meta.baselineScore < 0) {
      evaluate(id)
      meta = readMeta(id)
    }
    val candidate = artifact(ws, "candidate", meta.language)
    val best = artifact(ws, "best", meta.language)
    val limit = if (maxIterations > 0) minOf(maxIterations, candidates.size) else candidates.size
    for (i in 0 until limit) {
      propose(id, candidates[i])
      val fitness = evaluate(id)
      meta = readMeta(id)
      if (fitness.allPass && fitness.score >= meta.baselineScore) {
        best.writeText(candidate.readText())
        break
      }
      candidate.writeText(best.readText())
    }
    return readMeta(id)
  }

  /** Copies the best virtual copy back over the live artifact, only if every test passes. */
  fun promote(id: String): SelfImproveMeta {
    val meta = readMeta(id)
    require(meta.bestTotal > 0 && meta.bestPassed == meta.bestTotal) {
      "refusing to promote: best version passes ${meta.bestPassed}/${meta.bestTotal} tests"
    }
    require(meta.bestScore >= meta.baselineScore) { "refusing to promote: no improvement over baseline" }
    val target = resolveWithinRoot(root, meta.target)
    target.parentFile?.mkdirs()
    target.writeText(artifact(workspace(id), "best", meta.language).readText())
    val updated = meta.copy(promoted = true)
    writeMeta(updated)
    return updated
  }

  /** Restores the original snapshot over the live artifact, undoing a promotion. */
  fun rollback(id: String): SelfImproveMeta {
    val meta = readMeta(id)
    val target = resolveWithinRoot(root, meta.target)
    target.writeText(artifact(workspace(id), "original", meta.language).readText())
    val updated = meta.copy(promoted = false)
    writeMeta(updated)
    return updated
  }

  /** Returns the current workspace state. */
  fun status(id: String): SelfImproveMeta = readMeta(id)

  companion object {
    /** Builds the in-runtime test harness wrapping a module and its test spec for [language]. */
    fun composeHarness(
      module: String,
      tests: String,
      language: String = SelfImproveHarness.LANGUAGE_JS,
    ): String = SelfImproveHarness.compose(module, tests, language)

    /** Parses the runtime's raw JSON envelope into a [Fitness]. */
    fun parseFitness(raw: String, moshi: Moshi = Moshi.Builder().build()): Fitness {
      val outcome =
        try {
          moshi.adapter(SandboxOutcome::class.java).fromJson(raw)
        } catch (e: Exception) {
          null
        } ?: return Fitness(0, 0, listOf("invalid sandbox output"))
      if (!outcome.error.isNullOrEmpty()) return Fitness(0, 0, listOf(outcome.error))
      val jsonPart = outcome.result.orEmpty().substringBefore("\n[console]").trim()
      // Python harnesses print the report as the last stdout line; module/test prints may precede
      // it. Fall back to the last non-empty line so noisy stdout does not break fitness parsing.
      val report =
        tryReport(jsonPart, moshi)
          ?: tryReport(jsonPart.lines().lastOrNull { it.isNotBlank() }?.trim().orEmpty(), moshi)
          ?: return Fitness(0, 0, listOf("could not parse test output: $jsonPart"))
      val errors =
        report.results.filter { !it.pass }.map { "${it.name}: ${it.error ?: "failed"}" }.ifEmpty {
          if (report.passed < report.total) {
            listOf("${report.total - report.passed} test(s) failed without detail")
          } else {
            emptyList()
          }
        }
      return Fitness(report.total, report.passed, errors)
    }

    private fun tryReport(json: String, moshi: Moshi): TestReport? =
      try {
        if (json.isBlank()) null else moshi.adapter(TestReport::class.java).fromJson(json)
      } catch (e: Exception) {
        null
      }
  }
}
