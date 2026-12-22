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

package com.google.ai.edge.gallery.ui.llmchat

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.gallery.data.Accelerator
import com.google.ai.edge.gallery.data.BackendSpec
import com.google.ai.edge.gallery.data.LlmProfile
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelDownloadInfo
import com.google.ai.edge.gallery.data.RuntimeType
import com.google.ai.edge.gallery.data.createLlmChatConfigs
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression test for the app crash on a native inference failure. The provisioned Qwen2.5 LiteRT-LM
 * file has a baked chat template that rejects sequence-typed content ("string + sequence"), so
 * sendMessageAsync throws synchronously. [LlmChatModelHelper.runInference] must report that failure
 * through onError instead of rethrowing it (rethrowing escapes the inference coroutine and crashes
 * the whole app). Requires the E2E Qwen model provisioned under files/e2e_models.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalApi::class)
class LlmChatInferenceErrorInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val modelPath = File(context.filesDir, "e2e_models/qwen2.5-1.5b-q8.litertlm").absolutePath

  @Test
  fun nativeInferenceFailure_reportsError_withoutThrowing() {
    Assume.assumeTrue("E2E model not provisioned at $modelPath", File(modelPath).exists())
    // Use the model's baked template (no override) so the native template failure is triggered.
    ExperimentalFlags.overwritePromptTemplate = null

    val model =
      Model(
        name = "Qwen-InferenceError",
        displayName = "Qwen Inference Error",
        downloadInfo = ModelDownloadInfo(localModelFilePathOverride = modelPath),
        backendSpec =
          BackendSpec(runtimeType = RuntimeType.LITERT_LM, accelerators = listOf(Accelerator.CPU)),
        configs =
          createLlmChatConfigs(
            defaultMaxToken = 1024,
            defaultTopK = 1,
            defaultTemperature = 0.1f,
            accelerators = listOf(Accelerator.CPU),
          ),
        llmProfile = LlmProfile(maxTokens = 1024),
      )
    model.preProcess()

    val initLatch = CountDownLatch(1)
    var initError = ""
    LlmChatModelHelper.initialize(
      context = context,
      model = model,
      taskId = "llm_chat",
      supportImage = false,
      supportAudio = false,
      onDone = { error ->
        initError = error
        initLatch.countDown()
      },
    )
    assertTrue("model init timed out", initLatch.await(300, TimeUnit.SECONDS))
    assertTrue("model init failed: $initError", initError.isEmpty())

    val errors = mutableListOf<String>()
    val settled = CountDownLatch(1)
    // Must not throw: a native failure before the message is sent has to surface via onError.
    LlmChatModelHelper.runInference(
      model = model,
      input = "Reply with the word hello",
      resultListener = { _, _, _ -> },
      cleanUpListener = { settled.countDown() },
      onError = { message ->
        errors.add(message)
        settled.countDown()
      },
    )
    assertTrue("inference neither errored nor completed in time", settled.await(60, TimeUnit.SECONDS))
    assertTrue("expected onError to receive the native failure, got=$errors", errors.isNotEmpty())
    LlmChatModelHelper.cleanUp(model) {}
  }
}