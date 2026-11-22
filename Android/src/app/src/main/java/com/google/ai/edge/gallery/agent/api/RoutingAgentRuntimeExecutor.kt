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
import com.google.ai.edge.gallery.agent.DefaultAgentRuntimeExecutor
import kotlinx.coroutines.flow.Flow

/**
 * Routes agent execution between the on-device LiteRT-LM executor and the external API executor.
 * When an API provider is active in [ApiProviderRegistry], inference goes through the API; the
 * tool layer, skills and UI action channel stay identical on both paths.
 *
 * The route is chosen at [initialize] time; re-initialize the chat (switch model or start a new
 * session) after activating/deactivating a provider.
 */
class RoutingAgentRuntimeExecutor(
  private val defaultExecutor: DefaultAgentRuntimeExecutor,
  private val apiExecutor: ApiAgentRuntimeExecutor,
  private val registry: ApiProviderRegistry,
) : AgentRuntimeExecutor {

  private var routed: AgentRuntimeExecutor = defaultExecutor

  override val activeSessionId: String?
    get() = routed.activeSessionId

  override suspend fun initialize(
    context: Context,
    config: AgentRuntimeConfig,
    onDone: (String) -> Unit,
  ) {
    routed = if (registry.activeProvider != null) apiExecutor else defaultExecutor
    routed.initialize(context, config, onDone)
  }

  override fun executeStream(
    context: AgentExecutionContext,
    request: AgentRequest,
  ): Flow<AgentEvent> = routed.executeStream(context, request)

  override suspend fun execute(
    context: AgentExecutionContext,
    request: AgentRequest,
  ): AgentResponse = routed.execute(context, request)

  override fun interrupt() {
    routed.interrupt()
  }

  override suspend fun resetSession(config: AgentRuntimeConfig) {
    routed.resetSession(config)
  }

  override fun cleanUp(onDone: () -> Unit) {
    defaultExecutor.cleanUp {}
    apiExecutor.cleanUp {}
    onDone()
  }
}