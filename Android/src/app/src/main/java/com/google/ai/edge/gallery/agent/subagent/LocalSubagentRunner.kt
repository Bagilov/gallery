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

package com.google.ai.edge.gallery.agent.subagent

import android.content.Context
import com.google.ai.edge.gallery.agent.AgentExecutionContext
import com.google.ai.edge.gallery.agent.AgentRequest
import com.google.ai.edge.gallery.agent.AgentRuntimeConfig
import com.google.ai.edge.gallery.agent.DefaultAgentRuntimeExecutor
import com.google.ai.edge.gallery.agent.sessions.ContextCompactor
import com.google.ai.edge.gallery.agent.sessions.DefaultLlmSessionManager
import com.google.ai.edge.gallery.agent.sessions.generateSessionId
import com.google.ai.edge.gallery.customtasks.common.CustomTask
import com.google.ai.edge.gallery.data.ChatSessionRepository
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.ai.edge.gallery.skills.NoOpSkillsProvider
import com.google.ai.edge.gallery.tools.RunIntentTool
import com.google.ai.edge.gallery.tools.RuntimeToolDispatcher
import com.google.ai.edge.gallery.tools.RuntimeToolsProvider
import com.google.ai.edge.gallery.tools.ToolAction
import com.google.gson.Gson
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

private const val INIT_TIMEOUT_MS = 120_000L

private const val SUBAGENT_SYSTEM_PROMPT =
  "You are a local worker model. Complete the delegated task directly and concisely using your " +
    "own knowledge. Return only the final answer, without preamble."

/**
 * Runs the on-device local model as an isolated subagent worker, so an external API orchestrator
 * can delegate self-contained subtasks to it. Two modes are exposed:
 * - [run] (`delegate_to_local_model`): a knowledge worker with no tools or skills that answers from
 *   its own knowledge.
 * - [runToolTask] (`delegate_tool_task`): a tool-executor worker given the `runIntent` tool with
 *   constrained decoding, so it actually performs Android actions and returns their raw results.
 *
 * Each run uses a private [Model.copy] (its own engine/instance) and a fresh session manager, so it
 * never disturbs the main chat session, its tools or its conversation. Runs are serialized and the
 * engine is always released afterwards.
 */
@Singleton
class LocalSubagentRunner
@Inject
constructor(
  @ApplicationContext private val context: Context,
  private val chatSessionRepository: ChatSessionRepository,
  private val contextCompactor: ContextCompactor,
  @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
  private val customTasks: Lazy<Set<@JvmSuppressWildcards CustomTask>>,
) {
  private val mutex = Mutex()

  /** Resolves a local LiteRT-LM model by name, falling back to the first available local model. */
  fun resolveModel(modelName: String): Model? {
    val localModels =
      customTasks.get().asSequence().flatMap { it.task.models }.filter { it.isLiteRtLm }.toList()
    return localModels.firstOrNull { it.name == modelName } ?: localModels.firstOrNull()
  }

  /** Runs [task] on the local model and returns a textual result map for the calling tool. */
  suspend fun run(task: String, modelName: String): Map<String, String> =
    mutex.withLock {
      val model =
        resolveModel(modelName)
          ?: return@withLock mapOf("status" to "failed", "error" to "No local model available.")
      val localModel = model.copy()
      val sessionManager =
        DefaultLlmSessionManager(
          context = context,
          chatSessionRepository = chatSessionRepository,
          contextCompactor = contextCompactor,
          ioDispatcher = ioDispatcher,
        )
      val executor =
        DefaultAgentRuntimeExecutor(
          skillsProvider = NoOpSkillsProvider(),
          toolsProvider = RuntimeToolsProvider(emptyList()),
          toolDispatcher = RuntimeToolDispatcher(),
          llmSessionManager = sessionManager,
        )
      val sessionId = generateSessionId()
      val config =
        AgentRuntimeConfig(
          model = localModel,
          taskId = "subagent",
          sessionId = sessionId,
          actionChannel = null,
          supportImage = false,
          supportAudio = false,
          systemInstruction = SUBAGENT_SYSTEM_PROMPT,
          enableConversationConstrainedDecoding = false,
        )
      try {
        val initDone = CompletableDeferred<String>()
        executor.initialize(context = context, config = config) { error -> initDone.complete(error) }
        val initError = withTimeoutOrNull(INIT_TIMEOUT_MS) { initDone.await() }
        if (localModel.instance == null) {
          return@withLock mapOf(
            "status" to "failed",
            "error" to "Local model '${model.name}' is not initialized. ${initError.orEmpty()}",
          )
        }
        executor.resetSession(config)
        val response =
          executor.execute(
            AgentExecutionContext(),
            AgentRequest(query = task, metadata = mapOf(AgentRequest.SESSION_ID to sessionId)),
          )
        if (response.isSuccessful) {
          mapOf("status" to "ok", "model" to model.name, "answer" to response.output)
        } else {
          mapOf("status" to "failed", "model" to model.name, "error" to response.output)
        }
      } finally {
        executor.cleanUp {}
      }
    }

  /**
   * Runs [task] on the local model as a tool-executor worker: the model is given the `runIntent`
   * tool with constrained decoding so it actually performs Android actions (send_sms,
   * create_calendar_event, schedule_notification, file operations, ...) rather than answering from
   * knowledge. Returns the model's summary plus the raw executed intents and their results.
   *
   * [actionChannel] is forwarded from the delegating tool so permission prompts and progress events
   * surface in the main chat UI; without it, permission-gated intents cannot be granted.
   */
  suspend fun runToolTask(
    task: String,
    modelName: String,
    actionChannel: SendChannel<ToolAction>? = null,
  ): Map<String, String> =
    mutex.withLock {
      val model =
        resolveModel(modelName)
          ?: return@withLock mapOf("status" to "failed", "error" to "No local model available.")
      val localModel = model.copy()
      val recorder = RecordingRunIntentTool.wrapping(RunIntentTool(context, NoOpSkillsProvider()))
      val sessionManager =
        DefaultLlmSessionManager(
          context = context,
          chatSessionRepository = chatSessionRepository,
          contextCompactor = contextCompactor,
          ioDispatcher = ioDispatcher,
        )
      val executor =
        DefaultAgentRuntimeExecutor(
          skillsProvider = NoOpSkillsProvider(),
          toolsProvider = RuntimeToolsProvider(listOf(recorder)),
          toolDispatcher = RuntimeToolDispatcher(),
          llmSessionManager = sessionManager,
        )
      val sessionId = generateSessionId()
      val config =
        AgentRuntimeConfig(
          model = localModel,
          taskId = "subagent-tool",
          sessionId = sessionId,
          actionChannel = actionChannel,
          supportImage = false,
          supportAudio = false,
          systemInstruction = toolWorkerSystemPrompt(),
          enableConversationConstrainedDecoding = true,
        )
      try {
        val initDone = CompletableDeferred<String>()
        executor.initialize(context = context, config = config) { error -> initDone.complete(error) }
        val initError = withTimeoutOrNull(INIT_TIMEOUT_MS) { initDone.await() }
        if (localModel.instance == null) {
          return@withLock mapOf(
            "status" to "failed",
            "error" to "Local model '${model.name}' is not initialized. ${initError.orEmpty()}",
          )
        }
        executor.resetSession(config)
        val response =
          executor.execute(
            AgentExecutionContext(),
            AgentRequest(query = task, metadata = mapOf(AgentRequest.SESSION_ID to sessionId)),
          )
        val actions = Gson().toJson(recorder.records)
        if (response.isSuccessful) {
          mapOf(
            "status" to "ok",
            "model" to model.name,
            "answer" to response.output,
            "actions" to actions,
          )
        } else {
          mapOf(
            "status" to "failed",
            "model" to model.name,
            "error" to response.output,
            "actions" to actions,
          )
        }
      } finally {
        executor.cleanUp {}
      }
    }

  /** Function-calling system prompt for the tool worker, seeded with the current device time. */
  private fun toolWorkerSystemPrompt(): String {
    val now = LocalDateTime.now()
    val dateTime = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
    val dayOfWeek = now.format(DateTimeFormatter.ofPattern("EEEE"))
    return "You are a local tool-executor model. Perform the delegated Android action by calling " +
      "the runIntent tool with the correct intent name and JSON parameters. Use the current date " +
      "and time below for any scheduling. After the tool runs, return only a concise summary of " +
      "the action result, without preamble. Current date and time (YYYY-MM-DDTHH:MM:SS): " +
      "$dateTime. Day of week is $dayOfWeek."
  }
}