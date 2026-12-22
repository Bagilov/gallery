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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PyodideRuntimeTest {
  @Test
  fun validatePackages_accepts_requirements_and_splits_them() {
    assertNull(PyodideRuntime.validatePackages("numpy faiss-cpu"))
    assertNull(PyodideRuntime.validatePackages("numpy==2.1 pandas>=2.0"))
    assertEquals(listOf("numpy==2.1", "pandas>=2.0"), PyodideRuntime.splitPackages("numpy==2.1  pandas>=2.0"))
  }

  @Test
  fun validatePackages_rejects_shell_metacharacters_and_empty() {
    assertNotNull(PyodideRuntime.validatePackages("numpy; rm -rf ~"))
    assertNotNull(PyodideRuntime.validatePackages("numpy && echo x"))
    assertNotNull(PyodideRuntime.validatePackages("$(whoami)"))
    assertNotNull(PyodideRuntime.validatePackages(" "))
  }

  @Test
  fun validateCode_checks_empty_and_size() {
    assertNull(PyodideRuntime.validateCode("print(1)"))
    assertNotNull(PyodideRuntime.validateCode(""))
    assertNotNull(PyodideRuntime.validateCode("x".repeat(65_000)))
  }

  @Test
  fun capOutput_keeps_tail_within_limit() {
    val long = "a".repeat(9000) + "END"
    val capped = PyodideRuntime.capOutput(long)
    assertEquals(8000, capped.length)
    assertEquals(true, capped.endsWith("END"))
  }
}
