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
import com.google.ai.edge.gallery.data.Accelerator
import com.google.ai.edge.gallery.data.BackendSpec
import com.google.ai.edge.gallery.data.LlmProfile
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelDownloadInfo
import com.google.ai.edge.gallery.data.RuntimeType
import com.google.ai.edge.gallery.data.createLlmChatConfigs
import com.google.ai.edge.gallery.intents.FileSystemHandler
import com.google.ai.edge.gallery.tools.AskInfoToolAction
import com.google.ai.edge.gallery.tools.AskDeviceControlPermissionAction
import com.google.ai.edge.gallery.tools.AskMcpToolCallPermissionAction
import com.google.ai.edge.gallery.tools.CallJsToolAction
import com.google.ai.edge.gallery.tools.ChooseSaveDirectoryToolAction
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
 * End-to-end agent scenarios on the emulator with a real on-device model (Qwen2.5-1.5B q8
 * LiteRT-LM, provisioned via adb into files/e2e_models). Covers the three canonical agent tasks:
 * web information search, creating an app file, and searching the user's device filesystem.
 *
 * Run with: adb shell appops set com.google.aiedge.gallery MANAGE_EXTERNAL_STORAGE allow
 * (pre-granted so the shared-storage view is mounted at process start).
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalApi::class)
class AgentE2ETest {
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
    // The Qwen2.5 template baked into the LiteRT-LM file fails on sequence-typed message content
    // ("string + sequence"); override it with the official Qwen2.5 tool template adapted to
    // normalize content parts to text.
    com.google.ai.edge.litertlm.ExperimentalFlags.overwritePromptTemplate = QWEN_TOOL_TEMPLATE
    drainJob = scope.launch { for (action in actionChannel) respond(action) }

    val repository = E2EDataStoreRepository()
    val skills = E2ESkillsProvider()
    val mcp = E2EMcpServersProvider()
    val tools =
      RuntimeToolsProvider(
        listOf(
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
          sessionId = "e2e-${System.currentTimeMillis()}",
          actionChannel = actionChannel,
          supportImage = false,
          supportAudio = false,
          systemInstruction = SYSTEM_PROMPT,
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
  fun web_search_finds_information() {
    val response =
      runTurn(
        "Use the web_search tool to find out how tall the Eiffel Tower is in meters. " +
          "Then answer with the height."
      )
    assertTrue("agent turn failed: ${response.output}", response.isSuccessful)
    assertTrue(
      "web_search was not invoked; progress=$progressLabels",
      progressLabels.any { it.contains("Searching the web") },
    )
    assertTrue(response.output.isNotEmpty())
  }

  @Test
  fun creates_app_file_in_sandbox() {
    val response =
      runTurn(
        "Create a minimal HTML counter app file. You MUST call the local_shell tool once with " +
          "command set to exactly: " +
          "echo '<html><body><h1 id=c>0</h1><button onclick=c.textContent++>+1</button>" +
          "<script>0</script></body></html>' > apps/counter.html . " +
          "Do NOT use code_interpreter, run_intent or any other tool. " +
          "After local_shell succeeds, reply DONE."
      )
    assertTrue("agent turn failed: ${response.output}", response.isSuccessful)
    val root = FileSystemHandler.rootDir(context)
    val file = File(root, "apps/counter.html")
    val sandboxFiles =
      root.walkTopDown().filter { it.isFile }.joinToString { it.relativeTo(root).path }
    assertTrue(
      "counter app file was not created; output=${response.output}; " +
        "progress=$progressLabels; sandbox=[$sandboxFiles]",
      file.exists(),
    )
    val html = file.readText().lowercase()
    assertTrue("missing button; html=$html", html.contains("<button"))
    assertTrue("missing script; html=$html", html.contains("<script"))
  }

  @Test
  fun finds_information_in_device_filesystem() {
    val response =
      runTurn(
        "Use the file_search tool with path='device' to search the device storage for the text " +
          "'secret-marker-zebra-42'. The matching file mentions a project codename. " +
          "Reply with that codename."
      )
    assertTrue("agent turn failed: ${response.output}", response.isSuccessful)
    assertTrue(
      "file_search was not invoked; progress=$progressLabels",
      progressLabels.any { it.contains("Searching files") },
    )
    assertTrue(
      "codename not found in answer: ${response.output}",
      response.output.contains("ZEBRA", ignoreCase = true),
    )
  }

  @Test
  fun finds_device_file_by_absolute_path() {
    Assume.assumeTrue(
      "all files access not granted; pre-set appops before running",
      com.google.ai.edge.gallery.intents.SharedStorage.isGranted(),
    )
    val marker = "ORION-${System.currentTimeMillis()}"
    val probe = "agent_e2e_abs_${System.currentTimeMillis()}.txt"
    val devicePath = "/storage/emulated/0/Download/$probe"
    // Create via the app: shell-created files are invisible to the app's FUSE view on the emulator.
    val created =
      runBlocking {
        FileSystemHandler.writeFile(
          context,
          """{"directory":"device","path":"Download/$probe","content":"The project codename is $marker."}""",
        )
      }
    Assume.assumeTrue(
      "device storage not writable; pre-set appops before app start",
      created.startsWith("succeeded"),
    )
    Assume.assumeTrue(
      "grant not visible to this process; pre-set appops before running",
      File(devicePath).exists(),
    )
    try {
      val response =
        runTurn(
          "Use the file_search tool with path='/storage/emulated/0/Download' to search the device " +
            "storage for the text '$marker'. The matching file mentions a project codename. " +
            "Reply with that codename."
        )
      assertTrue("agent turn failed: ${response.output}", response.isSuccessful)
      assertTrue(
        "file_search was not invoked; progress=$progressLabels; output=${response.output}",
        progressLabels.any { it.contains("Searching files") },
      )
      assertTrue(
        "codename not found in answer: ${response.output}",
        response.output.contains("ORION", ignoreCase = true),
      )
    } finally {
      shell("rm -f $devicePath")
    }
  }

  private fun shell(command: String) {
    InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use {
      java.io.FileInputStream(it.fileDescriptor).readBytes()
    }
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

    private const val SYSTEM_PROMPT =
      "You are a helpful on-device agent. You have tools: web_search, file_search, " +
        "code_interpreter, local_shell, hosted_mcp, and run_intent for file operations " +
        "(read_file, write_file, list_files, delete_file, pick_file, export_file; " +
        "directory='device' addresses the whole device storage when all files access is granted; " +
        "absolute paths like /sdcard/Download/file.txt also address device storage). " +
        "Use tools to accomplish the task. Be concise. Do not ask the user questions; act."

    private const val QWEN_TOOL_TEMPLATE = E2EQwenToolTemplate.QWEN_TOOL_TEMPLATE
  }
}