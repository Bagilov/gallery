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

package com.google.ai.edge.gallery.customtasks.agentchat

import com.google.ai.edge.gallery.agent.PromptExpander
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the agent chat default prompts.
 *
 * Both prompts used to end in a refusal dead end ("No relevant skills found" / "No skills or
 * tools found") whenever no skill or tool matched the request. That broke ordinary questions,
 * including "what is on this photo" with an attached image: the model was forced to refuse even
 * though the image reached a vision-capable engine. The prompts must instead fall back to a
 * direct answer that can use attached images and audio.
 */
class AgentChatPromptsTest {
  @Test
  fun skills_only_prompt_falls_back_to_direct_answer() {
    val prompt = DEFAULT_SYSTEM_PROMPT_SKILLS_ONLY_TRIMMED
    assertFalse(prompt.contains("No relevant skills found"))
    assertTrue(prompt.contains("4. If no skill matches the request"))
    assertTrue(prompt.contains("Answer the user directly"))
    assertTrue(prompt.contains("If the user attached an image"))
    assertTrue(prompt.contains("If the user attached audio"))
    assertTrue(prompt.contains("same language as the user's request"))
  }

  @Test
  fun full_prompt_falls_back_to_direct_answer() {
    val prompt = DEFAULT_SYSTEM_PROMPT_TRIMMED
    assertFalse(prompt.contains("No skills or tools found"))
    assertTrue(prompt.contains("FLOW C: DIRECT ANSWER"))
    assertTrue(prompt.contains("7. If no skill and no MCP tool matches"))
    assertTrue(prompt.contains("If the user attached an image"))
    assertTrue(prompt.contains("If the user attached audio"))
  }

  @Test
  fun prompts_keep_substitution_placeholders() {
    assertTrue(DEFAULT_SYSTEM_PROMPT_SKILLS_ONLY_TRIMMED.contains("___SKILLS___"))
    assertTrue(DEFAULT_SYSTEM_PROMPT_TRIMMED.contains("___SKILLS___"))
    assertTrue(DEFAULT_SYSTEM_PROMPT_TRIMMED.contains("___TOOLS___"))
  }

  @Test
  fun prompt_expander_substitutes_skills_into_both_prompts() {
    val skills = "- Skill name: \"device-apps\"\n- Description: List installed apps."
    val expander = PromptExpander()
    val skillsOnly =
      expander.formatSystemInstructions(
        template = DEFAULT_SYSTEM_PROMPT_SKILLS_ONLY_TRIMMED,
        substitutions = mapOf("___SKILLS___" to skills),
      )
    assertTrue(skillsOnly.contains("device-apps"))
    assertFalse(skillsOnly.contains("___SKILLS___"))
    val full =
      expander.formatSystemInstructions(
        template = DEFAULT_SYSTEM_PROMPT_TRIMMED,
        substitutions = mapOf("___SKILLS___" to skills, "___TOOLS___" to ""),
      )
    assertTrue(full.contains("device-apps"))
    assertFalse(full.contains("___SKILLS___"))
    assertFalse(full.contains("___TOOLS___"))
  }

  @Test
  fun effective_prompt_switches_between_defaults_and_keeps_custom() {
    assertTrue(isDefaultSystemPrompt(DEFAULT_SYSTEM_PROMPT_TRIMMED))
    assertTrue(isDefaultSystemPrompt(DEFAULT_SYSTEM_PROMPT_SKILLS_ONLY_TRIMMED))
    assertFalse(isDefaultSystemPrompt("custom prompt"))
    assertEquals(
      DEFAULT_SYSTEM_PROMPT_SKILLS_ONLY_TRIMMED,
      getEffectiveBaseSystemPrompt(DEFAULT_SYSTEM_PROMPT_TRIMMED, hasMcpTools = false),
    )
    assertEquals(
      DEFAULT_SYSTEM_PROMPT_TRIMMED,
      getEffectiveBaseSystemPrompt(DEFAULT_SYSTEM_PROMPT_SKILLS_ONLY_TRIMMED, hasMcpTools = true),
    )
    assertEquals(
      "custom prompt",
      getEffectiveBaseSystemPrompt("custom prompt", hasMcpTools = false),
    )
  }
}
