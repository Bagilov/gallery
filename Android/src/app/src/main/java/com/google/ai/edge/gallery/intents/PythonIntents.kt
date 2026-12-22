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

package com.google.ai.edge.gallery.intents

import android.content.Context
import android.util.Log
import com.google.ai.edge.gallery.tools.PyodideToolAction
import com.google.ai.edge.gallery.tools.ToolAction
import com.google.ai.edge.gallery.tools.openai.PyodideRuntime
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import kotlinx.coroutines.channels.SendChannel
import org.json.JSONObject
import org.json.JSONTokener

@JsonClass(generateAdapter = true) data class PythonRunParams(val code: String)

@JsonClass(generateAdapter = true) data class PythonPipParams(val packages: String)

/**
 * Agent Python intents backed by the self-contained in-app Pyodide runtime (CPython in a WebView):
 * no external app or preinstalled Python is required. `python_pip` installs packages from PyPI via
 * micropip, `python_run` executes code, `python_info` reports the interpreter and installed
 * packages. Code/packages run in the isolated Pyodide virtual FS for the app session.
 */
object PythonIntents {
  private const val TAG = "AGPythonIntents"
  private val moshi = Moshi.Builder().build()

  suspend fun info(context: Context, actionChannel: SendChannel<ToolAction>?): String =
    runPyodide(actionChannel, PyodideRuntime.OPERATION_INFO, "")

  suspend fun run(
    context: Context,
    parameters: String,
    actionChannel: SendChannel<ToolAction>?,
  ): String {
    val params =
      parse(PythonRunParams::class.java, parameters)
        ?: return "failed: invalid python_run parameters"
    PyodideRuntime.validateCode(params.code)?.let { return "failed: $it" }
    return runPyodide(actionChannel, PyodideRuntime.OPERATION_RUN, params.code)
  }

  suspend fun pip(
    context: Context,
    parameters: String,
    actionChannel: SendChannel<ToolAction>?,
  ): String {
    val params =
      parse(PythonPipParams::class.java, parameters)
        ?: return "failed: invalid python_pip parameters"
    PyodideRuntime.validatePackages(params.packages)?.let { return "failed: $it" }
    val list = JSONObject.wrap(PyodideRuntime.splitPackages(params.packages)).toString()
    return runPyodide(actionChannel, PyodideRuntime.OPERATION_PIP, list)
  }

  private suspend fun runPyodide(
    actionChannel: SendChannel<ToolAction>?,
    operation: String,
    payload: String,
  ): String {
    if (actionChannel == null) {
      return "failed: the in-app Python runtime needs the AI Agent chat screen (no UI action channel)"
    }
    val action = PyodideToolAction(operation = operation, payload = payload)
    return try {
      actionChannel.send(action)
      val raw = action.result.await()
      val envelope =
        runCatching { JSONObject(JSONTokener(raw).nextValue() as String) }
          .getOrElse { JSONObject(raw) }
      val error = envelope.optString("error", "")
      if (error.isNotEmpty()) return "failed: $error"
      val result = PyodideRuntime.capOutput(envelope.optString("result", ""))
      if (result.isEmpty()) "succeeded (no output)" else "succeeded\n$result"
    } catch (e: Exception) {
      Log.e(TAG, "python operation failed", e)
      "failed: ${e.message ?: e.javaClass.simpleName}"
    }
  }

  private fun <T> parse(type: Class<T>, json: String): T? =
    try {
      moshi.adapter(type).fromJson(json)
    } catch (e: Exception) {
      Log.e(TAG, "failed to parse $json", e)
      null
    }
}
