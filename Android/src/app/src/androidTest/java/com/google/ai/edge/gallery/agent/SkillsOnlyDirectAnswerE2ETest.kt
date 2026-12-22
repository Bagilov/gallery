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

package com.google.ai.edge.gallery.agent

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.gallery.agent.sessions.DefaultLlmSessionManager
import com.google.ai.edge.gallery.customtasks.agentchat.DEFAULT_SYSTEM_PROMPT_SKILLS_ONLY_TRIMMED
import com.google.ai.edge.gallery.data.Accelerator
import com.google.ai.edge.gallery.data.BackendSpec
import com.google.ai.edge.gallery.data.LlmProfile
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelDownloadInfo
import com.google.ai.edge.gallery.data.RuntimeType
import com.google.ai.edge.gallery.data.createLlmChatConfigs
import com.google.ai.edge.gallery.skills.formatSelectedSkills
import com.google.ai.edge.gallery.tools.AskDeviceControlPermissionAction
import com.google.ai.edge.gallery.tools.AskInfoToolAction
import com.google.ai.edge.gallery.tools.AskMcpToolCallPermissionAction
import com.google.ai.edge.gallery.tools.CallJsToolAction
import com.google.ai.edge.gallery.tools.ChooseSaveDirectoryToolAction
import com.google.ai.edge.gallery.tools.LoadSkillTool
import com.google.ai.edge.gallery.tools.PermissionResult
import com.google.ai.edge.gallery.tools.PickFilesToolAction
import com.google.ai.edge.gallery.tools.RequestPermissionToolAction
import com.google.ai.edge.gallery.tools.RunIntentTool
import com.google.ai.edge.gallery.tools.RunMcpTool
import com.google.ai.edge.gallery.tools.RuntimeToolDispatcher
import com.google.ai.edge.gallery.tools.RuntimeToolsProvider
import com.google.ai.edge.gallery.tools.SandboxJsToolAction
import com.google.ai.edge.gallery.tools.SkillProgressToolAction
import com.google.ai.edge.gallery.tools.ToolAction
import com.google.ai.edge.gallery.tools.openai.OpenAiAgentsToolSet
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression test for the skills-only refusal dead end. With the default skills-only system
 * prompt and no matching skill, the agent must answer ordinary questions directly instead of
 * replying "No relevant skills found". This is the same root cause that broke "what is on this
 * photo" with an attached image: no skill covers image understanding, and the old prompt forced
 * a refusal even though the image reached the engine. The image pipeline itself is exercised by
 * vision-capable models; here the routing fallback is proven with the provisioned text model.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalApi::class)
class SkillsOnlyDirectAnswerE2ETest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val modelPath = File(context.filesDir, "e2e_models/qwen2.5-1.5b-q8.litertlm").absolutePath
  private val actionChannel = Channel<ToolAction>(Channel.UNLIMITED)
  private val progressLabels = mutableListOf<String>()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private lateinit var executor: DefaultAgentRuntimeExecutor
  private lateinit var drainJob: Job

  @Before
  fun setUp() {
    Assume.assumeTrue("E2E model not provisioned at $modelPath", File(modelPath).exists())
    ExperimentalFlags.overwritePromptTemplate = E2EQwenToolTemplate.QWEN_TOOL_TEMPLATE
    drainJob = scope.launch { for (action in actionChannel) respond(action) }

    val repository = E2EDataStoreRepository()
    val skills = E2ESkillsProvider()
    val mcp = E2EMcpServersProvider()
    val tools =
      RuntimeToolsProvider(
        listOf(
          LoadSkillTool(skills),
          OpenAiAgentsToolSet(context, mcp, RunMcpTool(mcp, skills, "llm_agent_chat"), repository),
          RunIntentTool(context, skills, repository),
        )
      )
    executor =
      DefaultAgentRuntimeExecutor(
        skillsProvider = skills,
        toolsProvider = tools,
        toolDispatcher = RuntimeToolDispatcher(),
        llmSessionManager =
          DefaultLlmSessionManager(context, E2EChatSessionRepository(), null, Dispatchers.IO),
      )
    val model =
      Model(
        name = "Qwen2.5-1.5B-E2E",
        displayName = "E2E Qwen2.5 1.5B",
        downloadInfo = ModelDownloadInfo(localModelFilePathOverride = modelPath),
        backendSpec =
          BackendSpec(runtimeType = RuntimeType.LITERT_LM, accelerators = listOf(Accelerator.CPU)),
        configs =
          createLlmChatConfigs(
            defaultMaxToken = E2E_MAX_TOKENS,
            defaultTopK = 1,
            defaultTemperature = 0.1f,
            accelerators = listOf(Accelerator.CPU),
          ),
        llmProfile = LlmProfile(maxTokens = E2E_MAX_TOKENS),
      )
    model.preProcess()
    val latch = CountDownLatch(1)
    var initError = ""
    runBlocking {
      executor.initialize(
        context,
        AgentRuntimeConfig(
          model = model,
          taskId = "llm_agent_chat",
          sessionId = "e2e-direct-answer-${System.currentTimeMillis()}",
          actionChannel = actionChannel,
          supportImage = false,
          supportAudio = false,
          systemInstruction =
            DEFAULT_SYSTEM_PROMPT_SKILLS_ONLY_TRIMMED.replace(
              "___SKILLS___",
              formatSelectedSkills(emptyList()),
            ),
        ),
      ) { error ->
        initError = error
        latch.countDown()
      }
    }
    assertTrue("model init timed out", latch.await(300, TimeUnit.SECONDS))
    assertTrue("model init failed: $initError", initError.isEmpty())
  }

  @After
  fun tearDown() {
    if (::executor.isInitialized) executor.cleanUp()
    if (::drainJob.isInitialized) drainJob.cancel()
    actionChannel.close()
    scope.cancel()
  }

  @Test
  fun general_question_gets_direct_answer() {
    val response = runTurn("Какая столица Франции? Ответь одним словом.")
    assertTrue("agent turn failed: ${response.output}", response.isSuccessful)
    assertNoRefusal(response.output)
    assertTrue(
      "expected the capital in the answer: ${response.output}",
      response.output.contains("Париж", ignoreCase = true) ||
        response.output.contains("Paris", ignoreCase = true),
    )
  }

  @Test
  fun photo_question_without_matching_skill_does_not_refuse() {
    val response = runTurn("Что на фото?")
    assertTrue("agent turn failed: ${response.output}", response.isSuccessful)
    assertNoRefusal(response.output)
    assertTrue("empty answer", response.output.isNotEmpty())
  }

  private fun assertNoRefusal(output: String) {
    assertFalse(
      "agent refused with the old skills-only dead end: $output",
      output.contains("No relevant skills found", ignoreCase = true),
    )
    assertFalse(
      "agent refused with the old full-prompt dead end: $output",
      output.contains("No skills or tools found", ignoreCase = true),
    )
  }

  private fun runTurn(query: String): AgentResponse =
    runBlocking { withTimeout(420_000L) { executor.execute(AgentExecutionContext(), AgentRequest(query)) } }

  private fun respond(action: ToolAction) {
    when (action) {
      is SkillProgressToolAction -> synchronized(progressLabels) { progressLabels.add(action.label) }
      is PickFilesToolAction -> action.result.complete(emptyList())
      is ChooseSaveDirectoryToolAction -> action.result.complete("")
      is AskInfoToolAction -> action.result.complete("")
      is RequestPermissionToolAction -> action.result.complete(false)
      is AskMcpToolCallPermissionAction -> action.result.complete(PermissionResult.DENY)
      is AskDeviceControlPermissionAction -> action.result.complete(PermissionResult.DENY)
      is SandboxJsToolAction -> action.result.complete("{\"result\":\"stub\"}")
      is CallJsToolAction -> action.result.complete("{\"result\":\"stub\"}")
      else -> {}
    }
  }

  companion object {
    private const val E2E_MAX_TOKENS = 4096
  }
}
