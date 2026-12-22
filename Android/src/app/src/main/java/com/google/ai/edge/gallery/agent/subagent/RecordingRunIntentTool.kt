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

import com.google.ai.edge.gallery.tools.RUN_INTENT_INTENT_PARAM_DESCRIPTION
import com.google.ai.edge.gallery.tools.RUN_INTENT_PARAMETERS_PARAM_DESCRIPTION
import com.google.ai.edge.gallery.tools.RUN_INTENT_TOOL_DESCRIPTION
import com.google.ai.edge.gallery.tools.RunIntentTool
import com.google.ai.edge.gallery.tools.ToolDefinition
import com.google.ai.edge.gallery.tools.ToolExecutionContext
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam

/** One executed intent captured from the local tool worker, with its raw result. */
data class IntentRecord(val intent: String, val parameters: String, val result: String)

/**
 * Wraps [RunIntentTool] for the local tool worker, recording each executed intent's raw result so
 * the orchestrator receives the action outcome itself, not only the model's textual summary.
 *
 * The exposed tool schema is identical to [RunIntentTool]; execution and context attachment are
 * delegated. The [execute] seam keeps the recording logic testable without an Android context.
 */
class RecordingRunIntentTool(
  private val execute: (intent: String, parameters: String) -> Map<String, String>,
  private val attach: (ToolExecutionContext) -> Unit = {},
) : ToolDefinition {
  override val alwaysAllow: Boolean = true
  override var executionContext: ToolExecutionContext? = null

  val records: MutableList<IntentRecord> = mutableListOf()

  override fun onAttach(context: ToolExecutionContext) {
    super.onAttach(context)
    attach(context)
  }

  /** Runs the delegated intent and records its raw result. */
  @Tool(description = RUN_INTENT_TOOL_DESCRIPTION)
  fun runIntent(
    @ToolParam(description = RUN_INTENT_INTENT_PARAM_DESCRIPTION) intent: String,
    @ToolParam(description = RUN_INTENT_PARAMETERS_PARAM_DESCRIPTION) parameters: String,
  ): Map<String, String> {
    val result = execute(intent, parameters)
    records.add(IntentRecord(intent = intent, parameters = parameters, result = result["result"].orEmpty()))
    return result
  }

  companion object {
    /** Creates a recorder that delegates execution and context attachment to a real [RunIntentTool]. */
    fun wrapping(delegate: RunIntentTool): RecordingRunIntentTool =
      RecordingRunIntentTool(
        execute = { intent, parameters -> delegate.runIntent(intent, parameters) },
        attach = { context -> delegate.onAttach(context) },
      )
  }
}
