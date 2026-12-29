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
import com.google.ai.edge.gallery.agent.AgentEvent
import com.google.ai.edge.gallery.agent.AgentExecutionContext
import com.google.ai.edge.gallery.agent.AgentRequest
import com.google.ai.edge.gallery.agent.AgentResponse
import com.google.ai.edge.gallery.agent.AgentRuntimeConfig
import com.google.ai.edge.gallery.agent.AgentRuntimeExecutor
import com.google.ai.edge.gallery.tools.RuntimeToolsProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class StubExecutor : AgentRuntimeExecutor {
  override suspend fun initialize(
    context: Context,
    config: AgentRuntimeConfig,
    onDone: (String) -> Unit,
  ) = onDone("")

  override fun executeStream(
    context: AgentExecutionContext,
    request: AgentRequest,
  ): Flow<AgentEvent> = emptyFlow()

  override suspend fun execute(
    context: AgentExecutionContext,
    request: AgentRequest,
  ): AgentResponse = AgentResponse(output = "")

  override fun interrupt() {}

  override suspend fun resetSession(config: AgentRuntimeConfig) {}

  override fun cleanUp(onDone: () -> Unit) = onDone()
}

class RoutingAgentRuntimeExecutorTest {
  private fun executorWith(registry: ApiProviderRegistry): RoutingAgentRuntimeExecutor {
    val default = StubExecutor()
    val api =
      ApiAgentRuntimeExecutor(
        toolsProvider = RuntimeToolsProvider(listOf(TestToolSet())),
        registry = registry,
      )
    return RoutingAgentRuntimeExecutor(default, api, registry)
  }

  @Test
  fun resetsSessionOnError_localRoute_keepsRecoveryReset() {
    val registry = ApiProviderRegistry(FakeDataStoreRepository())
    assertTrue(executorWith(registry).resetsSessionOnError)
  }

  @Test
  fun resetsSessionOnError_apiRoute_preservesConversationHistory() {
    val registry =
      FakeDataStoreRepository().let { repository ->
        ApiProviderRegistry(repository).apply {
          save(
            ApiProviderConfig(
              id = "p1",
              displayName = "Test",
              baseUrl = "https://example.invalid/v1",
              apiKey = "k",
              model = "test-model",
            )
          )
          activate("p1")
        }
      }
    assertFalse(executorWith(registry).resetsSessionOnError)
  }
}
