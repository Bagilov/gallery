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

import com.google.ai.edge.gallery.agent.AgentEvent
import com.google.ai.edge.gallery.agent.AgentExecutionContext
import com.google.ai.edge.gallery.agent.AgentRequest
import com.google.ai.edge.gallery.agent.AgentRuntimeConfig
import com.google.ai.edge.gallery.data.EMPTY_MODEL
import com.google.ai.edge.gallery.tools.RuntimeToolsProvider
import com.google.ai.edge.litertlm.Message
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scripted transport: turn 1 requests a tool call, turn 2 finishes with text. */
private class ScriptedTransport : ChatApiTransport {
  var turn = 0
  val received = mutableListOf<List<ApiMessage>>()

  override fun stream(messages: List<ApiMessage>, tools: List<ApiToolSchema>): Flow<ApiStreamEvent> =
    flow {
      received.add(messages)
      turn++
      if (turn == 1) {
        emit(ApiStreamEvent.TextDelta("thinking "))
        emit(
          ApiStreamEvent.ToolCalls(
            listOf(ApiToolCall("call_1", "echo_text", """{"text":"hi","loud":true}"""))
          )
        )
      } else {
        emit(ApiStreamEvent.TextDelta("done: HI"))
      }
      emit(ApiStreamEvent.Completed)
    }
}

private class FailingTransport : ChatApiTransport {
  override fun stream(messages: List<ApiMessage>, tools: List<ApiToolSchema>): Flow<ApiStreamEvent> =
    flow { emit(ApiStreamEvent.Failed("boom")) }
}

class ApiAgentRuntimeExecutorTest {
  private fun registryWithActiveProvider(): ApiProviderRegistry {
    val repository = FakeDataStoreRepository()
    val registry = ApiProviderRegistry(repository)
    registry.save(
      ApiProviderConfig(
        id = "p1",
        displayName = "Test",
        baseUrl = "https://example.invalid/v1",
        apiKey = "k",
        model = "test-model",
      )
    )
    registry.activate("p1")
    return registry
  }

  @Test
  fun loop_executes_tool_call_then_terminates_with_final_text() = runBlocking {
    val tool = TestToolSet()
    val transport = ScriptedTransport()
    val executor =
      ApiAgentRuntimeExecutor(
        toolsProvider = RuntimeToolsProvider(listOf(tool)),
        registry = registryWithActiveProvider(),
        transportFactory = { transport },
      )
    val events =
      executor.executeStream(AgentExecutionContext(), AgentRequest(query = "echo hi")).toList()

    assertTrue(events.first() is AgentEvent.LoopInitiated)
    val terminated = events.filterIsInstance<AgentEvent.LoopTerminated>().single()
    assertEquals("done: HI", terminated.finalResponse)
    assertEquals(listOf("hi|true"), tool.invocations)
    assertEquals(2, transport.turn)
    val secondTurnMessages = transport.received[1]
    val toolResult = secondTurnMessages.filterIsInstance<ApiMessage.ToolResult>().single()
    assertEquals("call_1", toolResult.toolCallId)
    assertTrue(toolResult.content, toolResult.content.contains("HI"))
    assertTrue(secondTurnMessages.any { it is ApiMessage.Assistant && it.toolCalls.isNotEmpty() })
  }

  @Test
  fun loop_streams_text_deltas_as_agent_tokens() = runBlocking {
    val executor =
      ApiAgentRuntimeExecutor(
        toolsProvider = RuntimeToolsProvider(listOf(TestToolSet())),
        registry = registryWithActiveProvider(),
        transportFactory = { ScriptedTransport() },
      )
    val events =
      executor.executeStream(AgentExecutionContext(), AgentRequest(query = "q")).toList()
    val tokens = events.filterIsInstance<AgentEvent.StreamToken>().map { it.token }
    assertTrue(tokens.contains("thinking "))
    assertTrue(tokens.contains("done: HI"))
  }

  @Test
  fun loop_reports_transport_failure() = runBlocking {
    val executor =
      ApiAgentRuntimeExecutor(
        toolsProvider = RuntimeToolsProvider(listOf(TestToolSet())),
        registry = registryWithActiveProvider(),
        transportFactory = { FailingTransport() },
      )
    val events =
      executor.executeStream(AgentExecutionContext(), AgentRequest(query = "q")).toList()
    val error = events.filterIsInstance<AgentEvent.Error>().single()
    assertEquals("boom", error.errorMessage)
  }

  @Test
  fun loop_without_active_provider_emits_error() = runBlocking {
    val registry = ApiProviderRegistry(FakeDataStoreRepository())
    val executor =
      ApiAgentRuntimeExecutor(
        toolsProvider = RuntimeToolsProvider(listOf(TestToolSet())),
        registry = registry,
        transportFactory = { ScriptedTransport() },
      )
    val events =
      executor.executeStream(AgentExecutionContext(), AgentRequest(query = "q")).toList()
    assertTrue(events.any { it is AgentEvent.Error })
  }

  @Test
  fun execute_aggregates_final_response() = runBlocking {
    val executor =
      ApiAgentRuntimeExecutor(
        toolsProvider = RuntimeToolsProvider(listOf(TestToolSet())),
        registry = registryWithActiveProvider(),
        transportFactory = { ScriptedTransport() },
      )
    val response = executor.execute(AgentExecutionContext(), AgentRequest(query = "q"))
    assertTrue(response.isSuccessful)
    assertEquals("done: HI", response.output)
  }

  @Test
  fun executeStream_still_runs_after_cleanUp() = runBlocking {
    val executor =
      ApiAgentRuntimeExecutor(
        toolsProvider = RuntimeToolsProvider(listOf(TestToolSet())),
        registry = registryWithActiveProvider(),
        transportFactory = { ScriptedTransport() },
      )
    executor.executeStream(AgentExecutionContext(), AgentRequest(query = "q")).toList()
    executor.cleanUp {}
    val events =
      withTimeout(5_000) {
        executor.executeStream(AgentExecutionContext(), AgentRequest(query = "q")).toList()
      }
    assertTrue(events.any { it is AgentEvent.LoopTerminated })
  }

  @Test
  fun resetSession_seeds_restored_history_into_next_request() = runBlocking {
    val transport = ScriptedTransport()
    val executor =
      ApiAgentRuntimeExecutor(
        toolsProvider = RuntimeToolsProvider(listOf(TestToolSet())),
        registry = registryWithActiveProvider(),
        transportFactory = { transport },
      )
    executor.resetSession(
      AgentRuntimeConfig(
        model = EMPTY_MODEL,
        taskId = "t",
        initialMessages = listOf(Message.user("prior question"), Message.model("prior answer")),
      )
    )
    executor.executeStream(AgentExecutionContext(), AgentRequest(query = "follow up")).toList()
    val sent = transport.received[0]
    assertTrue(sent.any { it is ApiMessage.User && it.text == "prior question" })
    assertTrue(sent.any { it is ApiMessage.Assistant && it.text == "prior answer" })
    assertTrue(sent.any { it is ApiMessage.User && it.text == "follow up" })
  }

  @Test
  fun cleanUp_clears_restored_history() = runBlocking {
    val transport = ScriptedTransport()
    val executor =
      ApiAgentRuntimeExecutor(
        toolsProvider = RuntimeToolsProvider(listOf(TestToolSet())),
        registry = registryWithActiveProvider(),
        transportFactory = { transport },
      )
    executor.resetSession(
      AgentRuntimeConfig(
        model = EMPTY_MODEL,
        taskId = "t",
        initialMessages = listOf(Message.user("prior question")),
      )
    )
    executor.cleanUp {}
    executor.executeStream(AgentExecutionContext(), AgentRequest(query = "fresh")).toList()
    val sent = transport.received[0]
    assertFalse(sent.any { it is ApiMessage.User && it.text == "prior question" })
    assertTrue(sent.any { it is ApiMessage.User && it.text == "fresh" })
  }
}