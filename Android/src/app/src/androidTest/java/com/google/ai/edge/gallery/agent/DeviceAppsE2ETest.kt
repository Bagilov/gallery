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
import com.google.ai.edge.gallery.proto.Skill
import com.google.ai.edge.gallery.skills.SkillManager
import com.google.ai.edge.gallery.skills.SkillsProvider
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
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression test for the skills-only agent routing bug: with the default skills-only system
 * prompt (no MCP tools enabled), a question about installed apps must reach the list_apps tool
 * (via load_skill plus the device-apps instructions, or directly from the tool schema) instead
 * of answering that no skills or tools were found.
 *
 * The device-apps skill is parsed from the real assets/skills/device-apps/SKILL.md with the
 * production parser, and the system instruction is the production skills-only prompt with the
 * skills placeholder substituted, mirroring AgentChatTaskModule. The executor consumes the
 * system instruction verbatim, so the substitution must happen here.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalApi::class)
class DeviceAppsE2ETest {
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
    val deviceApps = readDeviceAppsSkill()
    drainJob = scope.launch { for (action in actionChannel) respond(action) }

    val repository = E2EDataStoreRepository()
    val skills =
      object : SkillsProvider {
        override suspend fun loadSkills(defaultDisabledSkills: Set<String>) {}

        override suspend fun getAvailableSkills(): List<Skill> = listOf(deviceApps)

        override suspend fun loadSkill(skillName: String): Skill? =
          if (skillName == deviceApps.name) deviceApps else null
      }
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
          sessionId = "e2e-device-apps-${System.currentTimeMillis()}",
          actionChannel = actionChannel,
          supportImage = false,
          supportAudio = false,
          systemInstruction =
            DEFAULT_SYSTEM_PROMPT_SKILLS_ONLY_TRIMMED.replace(
              "___SKILLS___",
              formatSelectedSkills(listOf(deviceApps)),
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
  fun skills_only_prompt_routes_to_list_apps() {
    val response = runTurn("Какие приложения есть в телефоне? Перечисли их.")
    assertTrue("agent turn failed: ${response.output}", response.isSuccessful)
    assertTrue(
      "list_apps was not invoked; progress=$progressLabels",
      progressLabels.any { it.contains("Listing installed apps") },
    )
    assertTrue("empty answer", response.output.isNotEmpty())
  }

  private fun runTurn(query: String): AgentResponse =
    runBlocking { withTimeout(420_000L) { executor.execute(AgentExecutionContext(), AgentRequest(query)) } }

  private fun readDeviceAppsSkill(): Skill {
    val raw =
      context.assets.open("skills/device-apps/SKILL.md").bufferedReader().use { it.readText() }
    val (skill, errors) = SkillManager.convertSkillMdToProto(raw, builtIn = true, selected = true)
    assertTrue("device-apps SKILL.md failed to parse: $errors", skill != null)
    return skill!!
  }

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
