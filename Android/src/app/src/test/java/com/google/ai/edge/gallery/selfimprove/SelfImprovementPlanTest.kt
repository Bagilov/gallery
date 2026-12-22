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

package com.google.ai.edge.gallery.selfimprove

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfImprovementPlanTest {
  private fun entry(name: String, instr: String = "i", desc: String = "d") =
    SkillSnapshotEntry(name = name, description = desc, instructions = instr, selected = true)

  @Test
  fun planRestore_deletes_skills_added_after_baseline() {
    val plan = planRestore(baseline = listOf(entry("a")), currentCustom = listOf(entry("a"), entry("b")))
    assertEquals(listOf("b"), plan.deleteNames)
    assertTrue(plan.upsert.isEmpty())
  }

  @Test
  fun planRestore_restores_modified_instructions() {
    val plan =
      planRestore(
        baseline = listOf(entry("a", instr = "old")),
        currentCustom = listOf(entry("a", instr = "new")),
      )
    assertTrue(plan.deleteNames.isEmpty())
    assertEquals(1, plan.upsert.size)
    assertEquals("old", plan.upsert.single().instructions)
  }

  @Test
  fun planRestore_recreates_deleted_skill() {
    val plan = planRestore(baseline = listOf(entry("a")), currentCustom = emptyList())
    assertTrue(plan.deleteNames.isEmpty())
    assertEquals(listOf("a"), plan.upsert.map { it.name })
  }

  @Test
  fun planRestore_no_changes_is_empty() {
    val plan = planRestore(baseline = listOf(entry("a")), currentCustom = listOf(entry("a")))
    assertTrue(plan.deleteNames.isEmpty() && plan.upsert.isEmpty())
  }
}
