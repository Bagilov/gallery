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

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.squareup.moshi.Moshi
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Result of one Termux background command, extracted from the plugin result bundle. */
data class TermuxResult(
  val stdout: String = "",
  val stderr: String = "",
  val exitCode: Int = -1,
  val errmsg: String = "",
)

/**
 * Executes a Python test harness inside Termux via the `com.termux.RUN_COMMAND` contract and returns
 * the same `{result}`/`{error}` envelope the JS sandbox produces, so [SelfImprovementEngine] treats
 * both runtimes uniformly.
 *
 * The harness is passed through stdin to `python3 -` (background command), so no shared-storage files
 * are needed. Termux delivers stdout/stderr/exit code back through a [PendingIntent] aimed at
 * [TermuxResultService], which completes the pending deferred keyed by execution id.
 *
 * Requires Termux installed, the `com.termux.permission.RUN_COMMAND` permission granted to this app,
 * and `allow-external-apps=true` in Termux's `~/.termux/termux.properties`.
 */
class TermuxPythonRunner(private val context: Context) : PythonRuntime {
  override val name: String = PythonRuntimeNames.TERMUX
  override val description: String =
    "External Termux CPython (full stdlib + pip). Requires Termux installed, RUN_COMMAND granted, " +
      "and allow-external-apps=true."

  /** Runs [harness] in Termux and returns a sandbox-style JSON envelope. */
  override suspend fun run(harness: String): String {
    if (!isAvailable()) {
      return envelopeFor("", "", -1, "Termux is not ready: $SETUP_HINT")
    }
    val id = nextId()
    val deferred = CompletableDeferred<TermuxResult>()
    pending[id] = deferred
    val resultIntent =
      Intent(context, TermuxResultService::class.java).putExtra(EXTRA_EXECUTION_ID, id)
    val pendingIntent =
      PendingIntent.getService(
        context,
        id,
        resultIntent,
        PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE,
      )
    val command = buildCommandIntent(harness, pendingIntent)
    return try {
      context.startService(command)
      val result = withTimeoutOrNull(TIMEOUT_MS) { deferred.await() }
      if (result == null) {
        envelopeFor("", "", -1, "Termux python execution timed out after ${TIMEOUT_MS / 1000}s")
      } else {
        envelopeFor(result.stdout, result.stderr, result.exitCode, result.errmsg)
      }
    } catch (e: Exception) {
      envelopeFor("", "", -1, "failed to start Termux command: ${e.message}")
    } finally {
      pending.remove(id)
    }
  }

  /**
   * Runs an arbitrary executable [path] with [arguments] in Termux (background) and returns its
   * result; optional [stdin] is fed to the process. Used by the agent Python container.
   */
  suspend fun runCommand(
    path: String,
    arguments: Array<String>,
    stdin: String? = null,
    timeoutMs: Long = 180_000L,
    label: String = "ai-agent python",
  ): TermuxResult {
    val id = nextId()
    val deferred = CompletableDeferred<TermuxResult>()
    pending[id] = deferred
    val resultIntent =
      Intent(context, TermuxResultService::class.java).putExtra(EXTRA_EXECUTION_ID, id)
    val pendingIntent =
      PendingIntent.getService(
        context,
        id,
        resultIntent,
        PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE,
      )
    val command =
      Intent().apply {
        setClassName(PACKAGE, SERVICE)
        action = ACTION
        putExtra(EXTRA_PATH, path)
        putExtra(EXTRA_ARGUMENTS, arguments)
        if (stdin != null) putExtra(EXTRA_STDIN, stdin)
        putExtra(EXTRA_BACKGROUND, true)
        putExtra(EXTRA_SESSION_ACTION, "0")
        putExtra(EXTRA_LABEL, label)
        putExtra(EXTRA_PENDING_INTENT, pendingIntent)
      }
    return try {
      context.startService(command)
      withTimeoutOrNull(timeoutMs) { deferred.await() }
        ?: TermuxResult(errmsg = "Termux command timed out after ${timeoutMs / 1000}s")
    } catch (e: Exception) {
      TermuxResult(errmsg = "failed to start Termux command: ${e.message}")
    } finally {
      pending.remove(id)
    }
  }

  /** True when Termux is installed and this app holds the RUN_COMMAND permission. */
  override fun isAvailable(): Boolean = packageInstalled() && permissionGranted()

  private fun packageInstalled(): Boolean =
    try {
      context.packageManager.getPackageInfo(PACKAGE, 0)
      true
    } catch (e: PackageManager.NameNotFoundException) {
      false
    }

  private fun permissionGranted(): Boolean =
    context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

  private fun buildCommandIntent(harness: String, pendingIntent: PendingIntent): Intent =
    Intent().apply {
      setClassName(PACKAGE, SERVICE)
      action = ACTION
      putExtra(EXTRA_PATH, PYTHON_PATH)
      putExtra(EXTRA_ARGUMENTS, arrayOf("-"))
      putExtra(EXTRA_STDIN, harness)
      putExtra(EXTRA_BACKGROUND, true)
      putExtra(EXTRA_SESSION_ACTION, "0")
      putExtra(EXTRA_LABEL, "self-improve python tests")
      putExtra(EXTRA_PENDING_INTENT, pendingIntent)
    }

  companion object {
    const val PACKAGE = "com.termux"
    const val SERVICE = "com.termux.app.RunCommandService"
    const val ACTION = "com.termux.RUN_COMMAND"
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    const val PYTHON_PATH = "\$PREFIX/bin/python3"
    const val SHELL_PATH = "/data/data/com.termux/files/usr/bin/sh"
    const val TERMUX_PACKAGE = "com.termux"
    const val EXTRA_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_STDIN = "com.termux.RUN_COMMAND_STDIN"
    const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    const val EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"
    const val EXTRA_LABEL = "com.termux.RUN_COMMAND_COMMAND_LABEL"
    const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"
    const val EXTRA_EXECUTION_ID = "com.google.ai.edge.gallery.termux.EXECUTION_ID"
    const val RESULT_BUNDLE = "result"
    const val RESULT_STDOUT = "stdout"
    const val RESULT_STDERR = "stderr"
    const val RESULT_EXIT_CODE = "exitCode"
    const val RESULT_ERRMSG = "errmsg"
    const val SETUP_HINT =
      "install Termux, grant 'Run commands in Termux environment' to this app, and set " +
        "allow-external-apps=true in ~/.termux/termux.properties"
    private const val TIMEOUT_MS = 120_000L

    /** Pending executions awaiting a result from [TermuxResultService]. */
    val pending = ConcurrentHashMap<Int, CompletableDeferred<TermuxResult>>()
    private val ids = AtomicInteger(1000)

    fun nextId(): Int = ids.incrementAndGet()

    /** Extracts the final JSON report line from harness stdout (ignores incidental prints). */
    fun extractReport(stdout: String): String =
      stdout.lines().map { it.trim() }.lastOrNull { it.startsWith("{") && it.endsWith("}") }
        ?: stdout.trim()

    /** Wraps a Termux result into the sandbox-style envelope consumed by the engine. */
    fun envelopeFor(stdout: String, stderr: String, exitCode: Int, errmsg: String): String {
      val adapter = Moshi.Builder().build().adapter(SandboxOutcome::class.java)
      if (errmsg.isNotEmpty()) return adapter.toJson(SandboxOutcome(error = errmsg))
      if (exitCode != 0) {
        val detail = stderr.ifEmpty { stdout }.take(500)
        return adapter.toJson(SandboxOutcome(error = "python exited $exitCode: $detail"))
      }
      return adapter.toJson(SandboxOutcome(result = extractReport(stdout)))
    }
  }
}
