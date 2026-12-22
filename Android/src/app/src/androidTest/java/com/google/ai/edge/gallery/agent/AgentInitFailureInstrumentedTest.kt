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
import com.google.ai.edge.gallery.tools.RuntimeToolDispatcher
import com.google.ai.edge.gallery.tools.RuntimeToolsProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression for the agent-init crash: when the native engine cannot be created (here forced with a
 * corrupt model file, mirroring "Failed to create engine ... Input tensor not found" on device),
 * [DefaultAgentRuntimeExecutor.initialize] must report the failure via onDone and return, not let
 * the stored initialization error escape through resetSession/awaitInitialization as an uncaught
 * exception that kills the process.
 */
@RunWith(AndroidJUnit4::class)
class AgentInitFailureInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun initialize_withCorruptModel_reportsErrorWithoutThrowing() {
    val corrupt = File(context.filesDir, "init_failure_corrupt.litertlm")
    corrupt.writeBytes(ByteArray(64) { it.toByte() })
    val executor =
      DefaultAgentRuntimeExecutor(
        skillsProvider = E2ESkillsProvider(),
        toolsProvider = RuntimeToolsProvider(),
        toolDispatcher = RuntimeToolDispatcher(),
        llmSessionManager =
          DefaultLlmSessionManager(context, E2EChatSessionRepository(), null, Dispatchers.IO),
      )
    try {
      val model =
        Model(
          name = "Corrupt-Init-Failure",
          displayName = "Corrupt model",
          downloadInfo = ModelDownloadInfo(localModelFilePathOverride = corrupt.absolutePath),
          backendSpec =
            BackendSpec(runtimeType = RuntimeType.LITERT_LM, accelerators = listOf(Accelerator.CPU)),
          configs =
            createLlmChatConfigs(
              defaultMaxToken = 64,
              defaultTopK = 1,
              defaultTemperature = 0.1f,
              accelerators = listOf(Accelerator.CPU),
            ),
          llmProfile = LlmProfile(maxTokens = 64),
        )
      model.preProcess()

      var initError: String? = null
      runBlocking {
        withTimeout(120_000) {
          executor.initialize(
            context,
            AgentRuntimeConfig(
              model = model,
              taskId = "llm_agent_chat",
              sessionId = "init-failure-${System.currentTimeMillis()}",
              supportImage = false,
              supportAudio = false,
              systemInstruction = "test",
            ),
          ) { error ->
            initError = error
          }
        }
      }

      assertNull("failed init must not leave a model instance", model.instance)
      assertTrue(
        "model must be marked Failed",
        model.initStatusFlow.value is Model.InitializationStatus.Failed,
      )
      assertNotNull("onDone must receive an error", initError)
      assertTrue("error must not be empty", initError!!.isNotEmpty())
    } finally {
      executor.cleanUp()
      corrupt.delete()
    }
  }
}