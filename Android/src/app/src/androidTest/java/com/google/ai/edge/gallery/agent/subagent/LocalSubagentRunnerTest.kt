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
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.gallery.agent.api.ToolSchemaGenerator
import com.google.ai.edge.gallery.agent.sessions.SummarizationContextCompactor
import com.google.ai.edge.gallery.customtasks.common.CustomTask
import com.google.ai.edge.gallery.data.ChatSessionRepository
import com.google.ai.edge.gallery.proto.ChatSessionProto
import com.google.ai.edge.gallery.tools.DelegateToLocalModelTool
import dagger.Lazy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeChatSessionRepository : ChatSessionRepository {
  override val chatSessions: Flow<List<ChatSessionProto>> = flowOf(emptyList())

  override suspend fun getAllChatSessions(): List<ChatSessionProto> = emptyList()

  override suspend fun saveChatSession(session: ChatSessionProto) {}

  override suspend fun deleteChatSession(sessionId: String) {}

  override suspend fun clearAllChatSessions() {}
}

/**
 * Verifies the delegation tool exposed to the external API orchestrator: its published schema, the
 * runner's guard when no local model exists, and that a tool call routes through the runner.
 */
class LocalSubagentRunnerTest {
  private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

  private fun runner(tasks: Set<CustomTask> = emptySet()): LocalSubagentRunner =
    LocalSubagentRunner(
      context = context,
      chatSessionRepository = FakeChatSessionRepository(),
      contextCompactor = SummarizationContextCompactor(),
      ioDispatcher = Dispatchers.IO,
      customTasks = Lazy { tasks },
    )

  @Test
  fun resolveModel_without_local_models_returns_null() {
    assertNull(runner().resolveModel(""))
  }

  @Test
  fun run_without_local_model_returns_failed() = runBlocking {
    val result = runner().run("do something", "")
    assertEquals("failed", result["status"])
    assertTrue(result["error"]!!.contains("No local model available"))
  }

  @Test
  fun delegate_tool_publishes_snake_case_schema_with_params() {
    val schemas = ToolSchemaGenerator.schemasFor(listOf(DelegateToLocalModelTool(runner())))
    val schema = schemas.single { it.name == "delegate_to_local_model" }
    assertTrue(schema.parametersJson.contains("\"task\""))
    assertTrue(schema.parametersJson.contains("\"modelName\""))
  }

  @Test
  fun delegate_tool_call_routes_through_runner() = runBlocking {
    val tools = listOf(DelegateToLocalModelTool(runner()))
    val result =
      ToolSchemaGenerator.invoke(
        tools,
        "delegate_to_local_model",
        """{"task":"do something","modelName":""}""",
      )
    assertTrue(result.contains("No local model available"))
  }
}