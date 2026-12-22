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

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented check of recursive self-improvement of the agent's own skills: save_skill creates a
 * custom skill, list_skills shows it, overwrite updates it (backing up the old version) and
 * rollback_skill restores the previous instructions.
 */
@RunWith(AndroidJUnit4::class)
class SkillAuthorIntentsInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val skillName = "it_self_skill"

  @Test
  fun save_list_update_and_rollback_skill() = runBlocking {
    val created =
      SkillAuthorIntents.save(
        context,
        """{"name":"$skillName","description":"first","instructions":"answer with one"}""",
      )
    assertTrue("create failed: $created", created.startsWith("succeeded"))

    val listed = SkillAuthorIntents.list(context)
    assertTrue("list should contain $skillName: $listed", listed.contains(skillName))

    val updated =
      SkillAuthorIntents.save(
        context,
        """{"name":"$skillName","description":"second","instructions":"answer with two","overwrite":true}""",
      )
    assertTrue("update failed: $updated", updated.startsWith("succeeded"))

    val manager =
      EntryPointAccessors.fromApplication(
          context.applicationContext,
          SkillManagerEntryPoint::class.java,
        )
        .skillManager()
    assertTrue(
      "instructions should be updated",
      manager.getSkill(skillName)?.instructions == "answer with two",
    )

    val rolled = SkillAuthorIntents.rollback(context, """{"name":"$skillName"}""")
    assertTrue("rollback failed: $rolled", rolled.startsWith("succeeded"))
    assertTrue(
      "instructions should be restored",
      manager.getSkill(skillName)?.instructions == "answer with one",
    )

    manager.deleteSkill(skillName)
  }
}
