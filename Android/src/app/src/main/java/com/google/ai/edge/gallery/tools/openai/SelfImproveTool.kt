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

import android.content.Context
import android.util.Log
import com.google.ai.edge.gallery.intents.FileSystemHandler
import com.google.ai.edge.gallery.tools.AskDeviceControlPermissionAction
import com.google.ai.edge.gallery.tools.PermissionResult
import com.google.ai.edge.gallery.tools.SandboxJsToolAction
import com.google.ai.edge.gallery.tools.SandboxPythonToolAction
import com.google.ai.edge.gallery.tools.SkillProgressToolAction
import com.google.ai.edge.gallery.tools.ToolDefinition
import com.google.ai.edge.gallery.tools.ToolExecutionContext
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "AGSelfImproveTool"

/** Parameters for the `self_improve` tool, parsed leniently from the model's JSON argument. */
@JsonClass(generateAdapter = true)
data class SelfImproveParams(
  val action: String = "",
  val id: String = "",
  val target: String = "",
  val language: String = "",
  val runtime: String = "",
  val code: String = "",
  val candidates: List<String> = emptyList(),
  val maxIterations: Int = 0,
)

/**
 * Exposes recursive self-improvement through an isolated virtual copy with testing. The agent
 * snapshots a JavaScript or Python artifact, writes a test spec as the fitness function, proposes
 * improved candidates, and the engine keeps only versions that pass more tests. JavaScript runs in
 * the WebView sandbox; Python runs in one of three selectable runtimes (built-in Skulpt WebView,
 * external Termux, or embedded native Chaquopy). Promotion back to the live artifact is gated on all
 * tests passing; rollback restores the original.
 *
 * Actions (passed as a JSON object in [action]):
 * - `clone` {id, target, language, runtime}: snapshot a sandbox file into a virtual workspace.
 * - `set_tests` {id, code}: write the test spec (uses `test`, `eq`, `assert`/`check`).
 * - `propose` {id, code}: write a candidate into the virtual copy.
 * - `evaluate` {id}: run the tests against the virtual copy and return fitness.
 * - `improve` {id, candidates, maxIterations}: recursive loop over candidate versions.
 * - `promote` {id}: adopt the best passing version into the live artifact.
 * - `rollback` {id}: restore the original snapshot.
 * - `status` {id}: return workspace state.
 * - `runtimes` {}: list Python runtimes and their availability.
 * - `termux_status` {}: report whether the Termux Python runtime is ready.
 */
class SelfImproveTool(private val context: Context) : ToolDefinition {
  override val alwaysAllow: Boolean = true
  override var executionContext: ToolExecutionContext? = null

  private val moshi: Moshi = Moshi.Builder().build()
  private val paramsAdapter = moshi.adapter(SelfImproveParams::class.java)
  private val metaAdapter = moshi.adapter(SelfImproveMeta::class.java)
  private val stringListAdapter =
    moshi.adapter<List<String>>(Types.newParameterizedType(List::class.java, String::class.java))

  private val termux: TermuxPythonRunner by lazy { TermuxPythonRunner(context) }

  // External-runtime approval is memoized for the duration of one tool call so an improve loop
  // prompts once, not per candidate; it is reset on every call so each new call re-confirms.
  private var approvedExternalRuntime: String? = null

  private val pythonRuntimes: List<PythonRuntime> by lazy {
    listOf(WebViewPythonRuntime { harness -> runPython(harness) }, termux, ChaquopyPythonRuntime())
  }

  private val engine: SelfImprovementEngine by lazy {
    SelfImprovementEngine(FileSystemHandler.rootDir(context)) { language, runtime, harness ->
      if (SelfImproveHarness.normalize(language) == SelfImproveHarness.LANGUAGE_PY) {
        val selected = PythonRuntimeNames.resolve(runtime, pythonRuntimes)
        when {
          selected == null -> unavailableRuntimeEnvelope()
          // Termux/Chaquopy run model-generated code outside the app sandbox with full user
          // privileges; require explicit user confirmation before executing (fail closed).
          selected.name != PythonRuntimeNames.WEBVIEW && !confirmExternalRuntime(selected.name) ->
            externalRuntimeDeniedEnvelope(selected.name)
          else -> selected.run(harness)
        }
      } else {
        runJs(harness)
      }
    }
  }

  @Tool(
    description =
      "Recursively self-improve a JavaScript or Python artifact through an isolated virtual copy with testing. Pass a JSON action: clone {id,target,language,runtime}, set_tests {id,code}, propose {id,code}, evaluate {id}, improve {id,candidates:[...],maxIterations}, promote {id}, rollback {id}, status {id}, runtimes {}, termux_status {}. language is 'javascript' (WebView sandbox) or 'python'. Python runtime is 'webview' (built-in Skulpt, default), 'termux' (full CPython), or 'chaquopy' (native); 'runtimes' lists availability. Tests use test(name,fn), eq(a,b,msg), assert/check(cond,msg). Promotion requires all tests to pass. An unavailable explicit runtime returns an error (only 'auto' falls back). External runtimes (termux/chaquopy) run model code outside the app sandbox with full user privileges and require explicit user confirmation; select them only when the user asks for full CPython."
  )
  fun selfImprove(
    @ToolParam(description = "JSON object with an 'action' field and action-specific parameters.")
    action: String
  ): Map<String, String> {
    approvedExternalRuntime = null
    val params =
      try {
        paramsAdapter.fromJson(action.ifEmpty { "{}" }) ?: SelfImproveParams()
      } catch (e: Exception) {
        return failed("invalid parameters: ${e.message}")
      }
    return try {
      runBlocking(Dispatchers.Default) { dispatch(params) }
    } catch (e: Exception) {
      Log.e(TAG, "self_improve failed", e)
      failed(e.message ?: "self-improvement failed")
    }
  }

  private suspend fun dispatch(params: SelfImproveParams): Map<String, String> {
    progress("Self-improvement: parsing action")
    val id = params.id
    return when (params.action.trim().lowercase()) {
      "clone" -> {
        progress("Cloning virtual copy of ${params.target}")
        val language = params.language.ifEmpty { SelfImproveHarness.LANGUAGE_JS }
        ok(metaAdapter.toJson(engine.clone(params.target, id, language, params.runtime)))
      }
      "set_tests" -> {
        engine.setTests(id, params.code)
        ok("tests written for $id")
      }
      "propose" -> {
        engine.propose(id, params.code)
        ok("candidate written for $id")
      }
      "evaluate" -> {
        progress("Testing virtual copy $id")
        val f = engine.evaluate(id)
        ok(
          "{\"total\":${f.total},\"passed\":${f.passed},\"score\":${f.score}," +
            "\"allPass\":${f.allPass},\"errors\":${stringListAdapter.toJson(f.errors)}}"
        )
      }
      "improve" -> {
        progress("Recursive self-improvement of $id")
        val meta = engine.improve(id, params.candidates, params.maxIterations)
        ok(metaAdapter.toJson(meta))
      }
      "promote" -> {
        progress("Promoting best version of $id")
        ok(metaAdapter.toJson(engine.promote(id)))
      }
      "rollback" -> ok(metaAdapter.toJson(engine.rollback(id)))
      "status" -> ok(metaAdapter.toJson(engine.status(id)))
      "runtimes" -> {
        val entries =
          pythonRuntimes.joinToString(",") { rt ->
            "{\"name\":\"${rt.name}\",\"available\":${rt.isAvailable()}," +
              "\"description\":\"${rt.description}\"}"
          }
        ok("{\"runtimes\":[$entries],\"default\":\"${PythonRuntimeNames.WEBVIEW}\"}")
      }
      "termux_status" -> {
        val ready = termux.isAvailable()
        ok("{\"ready\":$ready,\"hint\":\"${TermuxPythonRunner.SETUP_HINT}\"}")
      }
      "" -> failed("missing 'action' field")
      else -> failed("unknown action: ${params.action}")
    }
  }

  private suspend fun runJs(code: String): String {
    val channel = executionContext?.actionChannel ?: error("no execution channel available")
    val jsAction = SandboxJsToolAction(code = code)
    channel.send(jsAction)
    return withTimeoutOrNull(60_000L) { jsAction.result.await() } ?: error("test execution timed out")
  }

  private suspend fun runPython(code: String): String {
    val channel = executionContext?.actionChannel ?: error("no execution channel available")
    val pyAction = SandboxPythonToolAction(code = code)
    channel.send(pyAction)
    return withTimeoutOrNull(60_000L) { pyAction.result.await() } ?: error("python execution timed out")
  }

  private fun unavailableRuntimeEnvelope(): String =
    moshi
      .adapter(SandboxOutcome::class.java)
      .toJson(SandboxOutcome(error = "no Python runtime available; check the 'runtimes' action"))

  private fun ok(result: String): Map<String, String> = mapOf("status" to "succeeded", "result" to result)

  private fun failed(error: String): Map<String, String> = mapOf("status" to "failed", "error" to error)

  private suspend fun progress(label: String) {
    executionContext?.actionChannel?.send(SkillProgressToolAction(label = label, inProgress = true))
  }

  private suspend fun confirmExternalRuntime(name: String): Boolean {
    if (approvedExternalRuntime == name) return true
    val channel = executionContext?.actionChannel ?: return false
    val permissionAction =
      AskDeviceControlPermissionAction(
        actionDescription =
          "Run model-generated Python in the external '$name' runtime (full CPython outside the app sandbox, with your user privileges)?"
      )
    channel.send(permissionAction)
    return when (permissionAction.result.await()) {
      PermissionResult.DENY -> false
      PermissionResult.ALLOW_ONCE,
      PermissionResult.ALWAYS_ALLOW -> {
        approvedExternalRuntime = name
        true
      }
    }
  }

  private fun externalRuntimeDeniedEnvelope(name: String): String =
    moshi
      .adapter(SandboxOutcome::class.java)
      .toJson(SandboxOutcome(error = "user denied execution in the external '$name' runtime"))
}
