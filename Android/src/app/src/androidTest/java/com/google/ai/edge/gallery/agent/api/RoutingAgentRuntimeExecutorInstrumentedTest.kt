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
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.gallery.agent.AgentEvent
import com.google.ai.edge.gallery.agent.AgentExecutionContext
import com.google.ai.edge.gallery.agent.AgentRequest
import com.google.ai.edge.gallery.agent.AgentResponse
import com.google.ai.edge.gallery.agent.AgentRuntimeConfig
import com.google.ai.edge.gallery.agent.AgentRuntimeExecutor
import com.google.ai.edge.gallery.agent.E2EDataStoreRepository
import com.google.ai.edge.gallery.data.Model
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Records which delegate received each lifecycle call. */
private class RecordingExecutor(private val label: String) : AgentRuntimeExecutor {
  val calls = mutableListOf<String>()

  override val activeSessionId: String
    get() = "$label-session"

  override suspend fun initialize(
    context: Context,
    config: AgentRuntimeConfig,
    onDone: (String) -> Unit,
  ) {
    calls.add("initialize")
    onDone("")
  }

  override fun executeStream(
    context: AgentExecutionContext,
    request: AgentRequest,
  ): Flow<AgentEvent> {
    calls.add("executeStream")
    return emptyFlow()
  }

  override suspend fun execute(
    context: AgentExecutionContext,
    request: AgentRequest,
  ): AgentResponse {
    calls.add("execute")
    return AgentResponse(output = label)
  }

  override fun interrupt() {
    calls.add("interrupt")
  }

  override suspend fun resetSession(config: AgentRuntimeConfig) {
    calls.add("resetSession")
  }

  override fun cleanUp(onDone: () -> Unit) {
    calls.add("cleanUp")
    onDone()
  }
}

/**
 * The model picker activates API providers through [ApiProviderRegistry]; the routing executor must
 * follow that activation on (re-)initialization so the selected API model actually serves the chat.
 */
class RoutingAgentRuntimeExecutorInstrumentedTest {

  private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
  private val config = AgentRuntimeConfig(model = Model(name = "test-model"), taskId = "agent")

  private fun registry(): ApiProviderRegistry {
    val registry = ApiProviderRegistry(E2EDataStoreRepository())
    registry.save(
      ApiProviderConfig(
        id = "p1",
        displayName = "Test API",
        baseUrl = "https://example.invalid/v1",
        apiKey = "k",
        model = "api-model",
      )
    )
    return registry
  }

  private suspend fun initialize(executor: RoutingAgentRuntimeExecutor) {
    executor.initialize(context, config) {}
  }

  @Test
  fun initialize_without_active_provider_routes_to_default() = runBlocking {
    val default = RecordingExecutor("default")
    val api = RecordingExecutor("api")
    val executor = RoutingAgentRuntimeExecutor(default, api, registry())
    initialize(executor)
    assertEquals(listOf("initialize"), default.calls)
    assertEquals(emptyList<String>(), api.calls)
    assertEquals("default-session", executor.activeSessionId)
  }

  @Test
  fun initialize_with_active_provider_routes_to_api() = runBlocking {
    val default = RecordingExecutor("default")
    val api = RecordingExecutor("api")
    val registry = registry()
    registry.activate("p1")
    val executor = RoutingAgentRuntimeExecutor(default, api, registry)
    initialize(executor)
    assertEquals(listOf("initialize"), api.calls)
    assertEquals(emptyList<String>(), default.calls)
    assertEquals("api-session", executor.activeSessionId)
  }

  @Test
  fun reinitialize_after_activation_switches_to_api() = runBlocking {
    val default = RecordingExecutor("default")
    val api = RecordingExecutor("api")
    val registry = registry()
    val executor = RoutingAgentRuntimeExecutor(default, api, registry)
    initialize(executor)
    registry.activate("p1")
    initialize(executor)
    val response = executor.execute(AgentExecutionContext(), AgentRequest(query = "q"))
    assertEquals("api", response.output)
    assertTrue(api.calls.contains("execute"))
    assertTrue(default.calls.none { it == "execute" })
  }

  @Test
  fun activation_after_initialize_routes_execute_to_api_without_reinitialize() = runBlocking {
    val default = RecordingExecutor("default")
    val api = RecordingExecutor("api")
    val registry = registry()
    val executor = RoutingAgentRuntimeExecutor(default, api, registry)
    initialize(executor)
    registry.activate("p1")
    val response = executor.execute(AgentExecutionContext(), AgentRequest(query = "q"))
    assertEquals("api", response.output)
    assertTrue(api.calls.contains("execute"))
    assertTrue(default.calls.none { it == "execute" })
  }

  @Test
  fun activation_after_initialize_routes_executeStream_to_api_without_reinitialize() {
    val default = RecordingExecutor("default")
    val api = RecordingExecutor("api")
    val registry = registry()
    val executor = RoutingAgentRuntimeExecutor(default, api, registry)
    runBlocking { initialize(executor) }
    registry.activate("p1")
    executor.executeStream(AgentExecutionContext(), AgentRequest(query = "q"))
    assertTrue(api.calls.contains("executeStream"))
    assertTrue(default.calls.none { it == "executeStream" })
  }

  @Test
  fun reinitialize_after_deactivation_switches_back_to_default() = runBlocking {
    val default = RecordingExecutor("default")
    val api = RecordingExecutor("api")
    val registry = registry()
    registry.activate("p1")
    val executor = RoutingAgentRuntimeExecutor(default, api, registry)
    initialize(executor)
    registry.activate(null)
    initialize(executor)
    assertEquals(
      "default",
      executor.execute(AgentExecutionContext(), AgentRequest(query = "q")).output,
    )
  }

  @Test
  fun interrupt_and_resetSession_follow_routed_executor() = runBlocking {
    val default = RecordingExecutor("default")
    val api = RecordingExecutor("api")
    val registry = registry()
    registry.activate("p1")
    val executor = RoutingAgentRuntimeExecutor(default, api, registry)
    initialize(executor)
    executor.interrupt()
    executor.resetSession(config)
    assertEquals(listOf("initialize", "interrupt", "resetSession"), api.calls)
    assertEquals(emptyList<String>(), default.calls)
  }

  @Test
  fun cleanUp_releases_both_executors() = runBlocking {
    val default = RecordingExecutor("default")
    val api = RecordingExecutor("api")
    val executor = RoutingAgentRuntimeExecutor(default, api, registry())
    initialize(executor)
    var done = false
    executor.cleanUp { done = true }
    assertTrue(done)
    assertTrue(default.calls.contains("cleanUp"))
    assertTrue(api.calls.contains("cleanUp"))
  }

  @Test
  fun acceleratorLabel_is_api_only_when_provider_active() {
    val registry = registry()
    val executor =
      RoutingAgentRuntimeExecutor(RecordingExecutor("default"), RecordingExecutor("api"), registry)
    assertEquals("", executor.acceleratorLabel)
    registry.activate("p1")
    assertEquals("API", executor.acceleratorLabel)
    registry.activate(null)
    assertEquals("", executor.acceleratorLabel)
  }
}