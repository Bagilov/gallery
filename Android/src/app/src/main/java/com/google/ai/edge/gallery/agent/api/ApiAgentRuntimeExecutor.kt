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

package com.google.ai.edge.gallery.agent.api

import android.content.Context
import android.util.Log
import com.google.ai.edge.gallery.agent.AgentEvent
import com.google.ai.edge.gallery.agent.AgentExecutionContext
import com.google.ai.edge.gallery.agent.AgentRequest
import com.google.ai.edge.gallery.agent.AgentResponse
import com.google.ai.edge.gallery.agent.AgentRuntimeConfig
import com.google.ai.edge.gallery.agent.AgentRuntimeExecutor
import com.google.ai.edge.gallery.tools.ToolExecutionContext
import com.google.ai.edge.gallery.tools.ToolsProvider
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.Role
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "AGApiAgentExecutor"
private const val MAX_ITERATIONS = 25
private const val MAX_HISTORY_MESSAGES = 40

/**
 * [AgentRuntimeExecutor] that runs the agent ReAct loop against an external OpenAI-compatible API
 * instead of an on-device model. Mirrors the oh-my-pi design: one loop, injectable transport, the
 * same Gallery tool layer ([ToolsProvider] + [ToolSchemaGenerator]) on both paths.
 *
 * History is kept in memory per session; a sliding window trims old turns. Tool side effects
 * (progress panels, permission dialogs, pickers) flow through the same action channel as the
 * on-device executor.
 */
class ApiAgentRuntimeExecutor(
  private val toolsProvider: ToolsProvider,
  private val registry: ApiProviderRegistry,
  private val transportFactory: (ApiProviderConfig) -> ChatApiTransport = {
    OpenAiCompatibleTransport(it)
  },
) : AgentRuntimeExecutor {

  private val history = mutableListOf<ApiMessage>()
  private var restoredTurns: List<ApiMessage> = emptyList()
  private var systemInstruction: String? = null
  private var sessionConfig: AgentRuntimeConfig? = null
  private val loopJob = AtomicReference<Job?>(null)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  override val activeSessionId: String?
    get() = sessionConfig?.sessionId

  override val resetsSessionOnError: Boolean
    get() = false

  override suspend fun initialize(
    context: Context,
    config: AgentRuntimeConfig,
    onDone: (String) -> Unit,
  ) {
    sessionConfig = config
    systemInstruction = config.systemInstruction
    if (config.initialMessages.isNotEmpty()) {
      restoredTurns = toApiMessages(config.initialMessages)
    }
    synchronized(history) {
      history.clear()
      history.addAll(restoredTurns)
    }
    val executionContext =
      ToolExecutionContext(taskId = config.taskId, actionChannel = config.actionChannel)
    for (tool in toolsProvider.getAvailableTools()) {
      tool.onAttach(executionContext)
    }
    onDone("")
  }

  override fun executeStream(
    context: AgentExecutionContext,
    request: AgentRequest,
  ): Flow<AgentEvent> = callbackFlow {
    val provider = registry.activeProvider
    if (provider == null) {
      trySend(AgentEvent.Error("No active API provider. Add one in the API models panel."))
      close()
      return@callbackFlow
    }
    trySend(AgentEvent.LoopInitiated(request))
    synchronized(history) { history.add(ApiMessage.User(request.query)) }
    val transport = transportFactory(provider)
    val tools = ToolSchemaGenerator.schemasFor(toolsProvider.getAvailableTools())
    val job =
      scope.launch {
        val finalText = StringBuilder()
        try {
          var iterations = 0
          while (iterations < MAX_ITERATIONS) {
            iterations++
            trimHistory()
            val messages =
              synchronized(history) {
                buildList {
                  systemInstruction?.let { add(ApiMessage.System(it)) }
                  addAll(history)
                }
              }
            val assistantText = StringBuilder()
            var toolCalls: List<ApiToolCall> = emptyList()
            var failure: String? = null
            transport.stream(messages, tools).collect { event ->
              when (event) {
                is ApiStreamEvent.TextDelta -> {
                  assistantText.append(event.text)
                  trySend(AgentEvent.StreamToken(token = event.text))
                }
                is ApiStreamEvent.ToolCalls -> toolCalls = event.calls
                is ApiStreamEvent.Failed -> failure = event.message
                ApiStreamEvent.Completed -> {}
              }
            }
            if (failure != null) {
              trySend(AgentEvent.Error(failure!!))
              break
            }
            synchronized(history) {
              history.add(ApiMessage.Assistant(assistantText.toString(), toolCalls))
            }
            if (toolCalls.isEmpty()) {
              finalText.append(assistantText)
              break
            }
            for (call in toolCalls) {
              val result =
                withContext(Dispatchers.IO) {
                  ToolSchemaGenerator.invoke(
                    toolsProvider.getAvailableTools(),
                    call.name,
                    call.argumentsJson,
                  )
                }
              synchronized(history) {
                history.add(ApiMessage.ToolResult(call.id, call.name, result))
              }
            }
          }
          trySend(AgentEvent.LoopTerminated(finalText.toString()))
        } catch (e: CancellationException) {
          trySend(AgentEvent.LoopCancelled)
        } catch (e: Exception) {
          Log.e(TAG, "API agent loop failed", e)
          trySend(AgentEvent.Error(e.message ?: "API agent loop failed"))
        } finally {
          close()
        }
      }
    loopJob.set(job)
    awaitClose { job.cancel() }
  }

  override suspend fun execute(
    context: AgentExecutionContext,
    request: AgentRequest,
  ): AgentResponse {
    val output = StringBuilder()
    var successful = true
    var terminated = false
    executeStream(context, request).collect { event ->
      when (event) {
        is AgentEvent.StreamToken -> output.append(event.token)
        is AgentEvent.LoopTerminated -> {
          output.clear()
          output.append(event.finalResponse)
          terminated = true
        }
        is AgentEvent.Error -> successful = false
        is AgentEvent.LoopCancelled -> successful = false
        else -> {}
      }
    }
    return AgentResponse(output = output.toString(), isSuccessful = successful && terminated)
  }

  override fun interrupt() {
    loopJob.getAndSet(null)?.cancel()
  }

  override suspend fun resetSession(config: AgentRuntimeConfig) {
    sessionConfig = config
    systemInstruction = config.systemInstruction
    restoredTurns = toApiMessages(config.initialMessages)
    synchronized(history) {
      history.clear()
      history.addAll(restoredTurns)
    }
  }

  override fun cleanUp(onDone: () -> Unit) {
    loopJob.getAndSet(null)?.cancel()
    scope.coroutineContext[Job]?.cancelChildren()
    restoredTurns = emptyList()
    synchronized(history) { history.clear() }
    onDone()
  }

  private fun toApiMessages(messages: List<Message>): List<ApiMessage> =
    messages.mapNotNull { message ->
      val text = message.contents.toString()
      if (text.isEmpty()) {
        null
      } else if (message.role == Role.USER) {
        ApiMessage.User(text)
      } else {
        ApiMessage.Assistant(text)
      }
    }

  private fun trimHistory() {
    synchronized(history) {
      while (history.size > MAX_HISTORY_MESSAGES) {
        history.removeAt(0)
      }
      // Never start with a tool result whose assistant tool_calls turn was trimmed away: the
      // OpenAI-compatible API rejects such history.
      while (history.isNotEmpty() && history.first() is ApiMessage.ToolResult) {
        history.removeAt(0)
      }
    }
  }
}