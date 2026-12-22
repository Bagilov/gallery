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

package com.google.ai.edge.gallery.tools

import com.google.ai.edge.gallery.agent.subagent.LocalSubagentRunner
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Lets the external API orchestrator delegate a self-contained subtask to the on-device local
 * model and receive its answer. Exposed only while an API provider is active, so the on-device
 * main chat never sees it (avoiding self-delegation).
 */
class DelegateToLocalModelTool(private val runner: LocalSubagentRunner) : ToolDefinition {
  override val alwaysAllow: Boolean = true
  override var executionContext: ToolExecutionContext? = null

  /** Delegates a task to the local model and returns its final answer. */
  @Tool(
    description =
      "Delegate a self-contained subtask to the on-device local model and return its answer. " +
        "Use it for simple subtasks you want handled locally instead of by yourself."
  )
  fun delegateToLocalModel(
    @ToolParam(description = "Complete, self-contained instruction for the local model.")
    task: String,
    @ToolParam(description = "Optional local model name; empty string uses the default local model.")
    modelName: String,
  ): Map<String, String> = runBlocking(Dispatchers.Default) { runner.run(task, modelName) }

  /** Delegates an Android action to the local tool-executor worker and returns its results. */
  @Tool(
    description =
      "Delegate a self-contained Android action to the on-device local tool-executor model. " +
        "Unlike delegate_to_local_model (which returns a knowledge answer), this worker runs the " +
        "runIntent tool with constrained decoding to actually perform actions (send_sms, " +
        "create_calendar_event, schedule_notification, file operations, etc.) and returns the " +
        "executed intents with their raw results plus a summary. Use it for simple device actions " +
        "you want handled locally instead of by yourself."
  )
  fun delegateToolTask(
    @ToolParam(
      description = "Complete, self-contained instruction describing the Android action to perform."
    )
    task: String,
    @ToolParam(description = "Optional local model name; empty string uses the default local model.")
    modelName: String,
  ): Map<String, String> =
    runBlocking(Dispatchers.Default) {
      runner.runToolTask(task, modelName, executionContext?.actionChannel)
    }
}