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

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillAuthorIntentsTest {
  @Test
  fun validate_accepts_valid_skill() {
    assertNull(SkillAuthorIntents.validate("my-skill", "desc", "instructions"))
  }

  @Test
  fun validate_rejects_blank_name_or_instructions() {
    assertNotNull(SkillAuthorIntents.validate(" ", "d", "i"))
    assertNotNull(SkillAuthorIntents.validate("n", "d", " "))
  }

  @Test
  fun validate_rejects_oversized_values() {
    assertNotNull(
      SkillAuthorIntents.validate("n", "d", "x".repeat(SkillAuthorIntents.MAX_INSTRUCTIONS_CHARS + 1))
    )
    assertNotNull(
      SkillAuthorIntents.validate("n", "d".repeat(SkillAuthorIntents.MAX_DESCRIPTION_CHARS + 1), "i")
    )
    assertTrue(SkillAuthorIntents.validate("x".repeat(SkillAuthorIntents.MAX_NAME_CHARS), "d", "i") == null)
  }

  @Test
  fun backupFileName_is_sortable_by_time() {
    val a = SkillAuthorIntents.backupFileName(1_000L)
    val b = SkillAuthorIntents.backupFileName(2_000L)
    assertTrue(a < b)
    assertTrue(a.endsWith(".json"))
  }
}
