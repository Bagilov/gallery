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
import com.google.ai.edge.gallery.selfimprove.SelfImprovementManager
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented check of the self-improvement manager: a skill saved by the agent starts an
 * observing transaction; three consecutive failed actions roll it back (removing the new skill);
 * a recorded crash is rolled back on startup recovery.
 */
@RunWith(AndroidJUnit4::class)
class SelfImprovementInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val skillName = "it_si_skill"

  private fun manager() =
    EntryPointAccessors.fromApplication(
        context.applicationContext,
        SkillManagerEntryPoint::class.java,
      )
      .skillManager()

  @Test
  fun save_skill_transaction_rolls_back_after_failures() = runBlocking {
    manager().deleteSkill(skillName)
    SelfImprovementManager.rollback(context, "cleanup")

    val saved =
      SkillAuthorIntents.save(
        context,
        """{"name":"$skillName","description":"d","instructions":"i"}""",
      )
    assertTrue("save failed: $saved", saved.startsWith("succeeded"))
    val tx = SelfImprovementManager.current(context)
    assertNotNull(tx)
    assertEquals("observing", tx!!.status)

    repeat(SelfImprovementManager.FAILURES_TO_ROLLBACK) {
      SelfImprovementManager.recordActionResult(context, "list_applets", "failed: boom")
    }
    assertNull("skill should be rolled back (deleted)", manager().getSkill(skillName))
    val after = SelfImprovementManager.current(context)
    assertEquals("rolled_back", after!!.status)

    // Crash during observation is rolled back by startup recovery.
    val saved2 =
      SkillAuthorIntents.save(
        context,
        """{"name":"$skillName","description":"d","instructions":"i"}""",
      )
    assertTrue("save2 failed: $saved2", saved2.startsWith("succeeded"))
    SelfImprovementManager.recordCrash(context)
    SelfImprovementManager.recoverOnStartup(context)
    assertNull("skill should be rolled back after crash", manager().getSkill(skillName))
    assertEquals("rolled_back", SelfImprovementManager.current(context)!!.status)
  }
}
