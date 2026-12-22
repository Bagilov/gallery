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
import org.junit.Assert.assertTrue
import org.junit.Test

class PythonContainerTest {
  @Test
  fun validatePackages_accepts_requirements() {
    assertNull(PythonContainer.validatePackages("numpy faiss-cpu"))
    assertNull(PythonContainer.validatePackages("numpy==2.1 pandas>=2.0"))
    assertNull(PythonContainer.validatePackages("scikit-learn[alldeps]"))
  }

  @Test
  fun validatePackages_rejects_shell_metacharacters() {
    assertNotNull(PythonContainer.validatePackages("numpy; rm -rf ~"))
    assertNotNull(PythonContainer.validatePackages("numpy && echo x"))
    assertNotNull(PythonContainer.validatePackages("$(whoami)"))
    assertNotNull(PythonContainer.validatePackages(" "))
  }

  @Test
  fun validateCode_checks_empty_and_size() {
    assertNull(PythonContainer.validateCode("print(1)"))
    assertNotNull(PythonContainer.validateCode(""))
    assertNotNull(PythonContainer.validateCode("x".repeat(65_000)))
  }

  @Test
  fun clampTimeoutSeconds_defaults_and_clamps() {
    assertEquals(180, PythonContainer.clampTimeoutSeconds(0, 180))
    assertEquals(5, PythonContainer.clampTimeoutSeconds(1, 180))
    assertEquals(600, PythonContainer.clampTimeoutSeconds(99_999, 180))
    assertEquals(60, PythonContainer.clampTimeoutSeconds(60, 180))
  }

  @Test
  fun render_formats_success_and_failure() {
    val ok = PythonContainer.render(TermuxResult(stdout = "42\n", exitCode = 0))
    assertTrue(ok.startsWith("succeeded (exit 0)"))
    assertTrue(ok.contains("stdout:\n42"))
    val failed = PythonContainer.render(TermuxResult(stderr = "boom", exitCode = 1))
    assertTrue(failed.startsWith("failed (exit 1)"))
    assertTrue(failed.contains("stderr:\nboom"))
    val err = PythonContainer.render(TermuxResult(errmsg = "not ready"))
    assertEquals("failed: not ready", err)
  }
}
