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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Embedded native CPython runtime via Chaquopy, executing the harness in-process with the full
 * standard library. Accessed reflectively so the app compiles and runs without the Chaquopy
 * dependency: [isAvailable] is true only when `com.chaquo.python.Python` is on the classpath (i.e.
 * the Chaquopy Gradle plugin has been enabled in an AGP-compatible build). Until then this runtime
 * reports unavailable and the tool falls back to Skulpt or Termux.
 *
 * To enable: add the `com.chaquo.python` plugin and `implementation("com.chaquo.python:target:...")`
 * in a build using an Android Gradle plugin version Chaquopy supports, then `Python.start` is handled
 * by Chaquopy's auto-init provider.
 */
class ChaquopyPythonRuntime : PythonRuntime {
  override val name: String = PythonRuntimeNames.CHAQUOPY
  override val description: String =
    "Native CPython via Chaquopy (in-process, full stdlib). Requires enabling the Chaquopy plugin."

  override fun isAvailable(): Boolean =
    try {
      Class.forName("com.chaquo.python.Python")
      true
    } catch (e: Throwable) {
      false
    }

  override suspend fun run(harness: String): String {
    val adapter = Moshi.Builder().build().adapter(SandboxOutcome::class.java)
    if (!isAvailable()) {
      return adapter.toJson(SandboxOutcome(error = "chaquopy runtime is not enabled in this build"))
    }
    return withContext(Dispatchers.IO) {
      try {
        val python: Any =
          Class.forName("com.chaquo.python.Python").getMethod("getInstance").invoke(null)
            ?: error("Python.getInstance returned null")
        val builtins: Any = module(python, "builtins")
        val sys: Any = module(python, "sys")
        val io: Any = module(python, "io")
        val buffer: Any = callAttr(io, "StringIO") ?: error("no StringIO")
        val originalOut: Any? = getAttr(sys, "stdout")
        putAttr(sys, "stdout", buffer)
        try {
          callAttr(builtins, "exec", harness)
        } finally {
          putAttr(sys, "stdout", originalOut)
        }
        val out: String = callAttr(buffer, "getvalue").toString()
        adapter.toJson(SandboxOutcome(result = TermuxPythonRunner.extractReport(out)))
      } catch (e: Throwable) {
        adapter.toJson(SandboxOutcome(error = "chaquopy execution failed: ${e.message}"))
      }
    }
  }

  private fun module(python: Any, name: String): Any =
    python.javaClass.getMethod("getModule", String::class.java).invoke(python, name)

  private fun callAttr(target: Any, name: String, vararg args: Any?): Any? =
    target.javaClass
      .getMethod("callAttr", String::class.java, Array<Any>::class.java)
      .invoke(target, name, args)

  private fun getAttr(target: Any, name: String): Any? =
    target.javaClass.getMethod("getAttr", String::class.java).invoke(target, name)

  private fun putAttr(target: Any, name: String, value: Any?) {
    target.javaClass.getMethod("putAttr", String::class.java, Any::class.java).invoke(target, name, value)
  }
}
