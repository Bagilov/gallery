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
        "directory='device' addresses the whole device storage when all files access is granted). " +
        "Use tools to accomplish the task. Be concise. Do not ask the user questions; act."

    // Official Qwen2.5 tool template adapted for LiteRT-LM: message content may arrive as a
    // sequence of parts instead of a string, which breaks the stock template's "+" concatenation.
    // The content_text macro flattens parts to text; tool arguments are emitted verbatim when
    // already serialized.
    private const val QWEN_TOOL_TEMPLATE =
      """{%- macro content_text(content) -%}
{%- if content is string -%}
{{- content }}
{%- elif content is sequence -%}
{%- for part in content -%}
{%- if part is string -%}{{- part }}
{%- elif part['text'] is defined -%}{{- part['text'] }}
{%- endif -%}
{%- endfor -%}
{%- elif content is defined and content is not none -%}
{{- content }}
{%- endif -%}
{%- endmacro -%}
{%- if tools %}
    {{- '<|im_start|>system\n' }}
    {%- if messages[0]['role'] == 'system' %}
        {{- content_text(messages[0]['content']) }}
    {%- else %}
        {{- 'You are Qwen, created by Alibaba Cloud. You are a helpful assistant.' }}
    {%- endif %}
    {{- "\n\n# Tools\n\nYou may call one or more functions to assist with the user query.\n\nYou are provided with function signatures within <tools></tools> XML tags:\n<tools>" }}
    {%- for tool in tools %}
        {{- "\n" }}
        {{- tool | tojson }}
    {%- endfor %}
    {{- "\n</tools>\n\nFor each function call, return a json object with function name and arguments within <tool_call></tool_call> XML tags:\n<tool_call>\n{\"name\": <function-name>, \"arguments\": <args-json-object>}\n</tool_call><|im_end|>\n" }}
{%- else %}
    {%- if messages[0]['role'] == 'system' %}
        {{- '<|im_start|>system\n' }}{{ content_text(messages[0]['content']) }}{{ '<|im_end|>\n' }}
    {%- else %}
        {{- '<|im_start|>system\nYou are Qwen, created by Alibaba Cloud. You are a helpful assistant.<|im_end|>\n' }}
    {%- endif %}
{%- endif %}
{%- for message in messages %}
    {%- if (message.role == "user") or (message.role == "system" and not loop.first) or (message.role == "assistant" and not message.tool_calls) %}
        {{- '<|im_start|>' + message.role + '\n' }}{{ content_text(message.content) }}{{ '<|im_end|>' + '\n' }}
    {%- elif message.role == "assistant" %}
        {{- '<|im_start|>' + message.role }}
        {%- if message.content %}
            {{- '\n' }}{{ content_text(message.content) }}
        {%- endif %}
        {%- for tool_call in message.tool_calls %}
            {%- if tool_call.function is defined %}
                {%- set tool_call = tool_call.function %}
            {%- endif %}
            {{- '\n<tool_call>\n{"name": "' }}
            {{- tool_call.name }}
            {{- '", "arguments": ' }}
            {%- if tool_call.arguments is string %}
                {{- tool_call.arguments }}
            {%- else %}
                {{- tool_call.arguments | tojson }}
            {%- endif %}
            {{- '}\n</tool_call>' }}
        {%- endfor %}
        {{- '<|im_end|>\n' }}
    {%- elif message.role == "tool" %}
        {%- if (loop.index0 == 0) or (messages[loop.index0 - 1].role != "tool") %}
            {{- '<|im_start|>user' }}
        {%- endif %}
        {{- '\n<tool_response>\n' }}{{ content_text(message.content) }}{{ '\n</tool_response>' }}
        {%- if loop.last or (messages[loop.index0 + 1].role != "tool") %}
            {{- '<|im_end|>\n' }}
        {%- endif %}
    {%- endif %}
{%- endfor %}
{%- if add_generation_prompt %}
    {{- '<|im_start|>assistant\n' }}
{%- endif %}"""
  }
}