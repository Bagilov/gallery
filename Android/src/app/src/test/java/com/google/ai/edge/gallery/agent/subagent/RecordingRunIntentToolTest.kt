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

import com.google.ai.edge.gallery.tools.ToolExecutionContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [RecordingRunIntentTool], the recording wrapper used by the local tool worker. The
 * execute seam is a plain lambda, so the recording behaviour is verified without an Android context
 * or a real intent handler.
 */
class RecordingRunIntentToolTest {
  @Test
  fun runIntent_records_intent_parameters_and_raw_result() {
    val tool =
      RecordingRunIntentTool(
        execute = { _, _ -> mapOf("action" to "send_sms", "result" to "sent to +123") }
      )
    tool.runIntent("send_sms", "{\"to\":\"+123\"}")
    assertEquals(1, tool.records.size)
    assertEquals(IntentRecord("send_sms", "{\"to\":\"+123\"}", "sent to +123"), tool.records[0])
  }

  @Test
  fun runIntent_returns_delegate_map_unchanged() {
    val delegateResult = mapOf("action" to "mkdir", "parameters" to "{}", "result" to "created")
    val tool = RecordingRunIntentTool(execute = { _, _ -> delegateResult })
    assertSame(delegateResult, tool.runIntent("mkdir", "{}"))
  }

  @Test
  fun runIntent_missing_result_key_records_empty_string() {
    val tool = RecordingRunIntentTool(execute = { _, _ -> mapOf("error" to "Tool not found") })
    tool.runIntent("unknown", "{}")
    assertEquals(IntentRecord("unknown", "{}", ""), tool.records[0])
  }

  @Test
  fun runIntent_multiple_calls_accumulate_in_order() {
    val tool =
      RecordingRunIntentTool(execute = { intent, _ -> mapOf("result" to "ok:$intent") })
    tool.runIntent("send_sms", "{}")
    tool.runIntent("create_calendar_event", "{}")
    tool.runIntent("schedule_notification", "{}")
    assertEquals(
      listOf("ok:send_sms", "ok:create_calendar_event", "ok:schedule_notification"),
      tool.records.map { it.result },
    )
  }

  @Test
  fun records_are_empty_before_any_call() {
    val tool = RecordingRunIntentTool(execute = { _, _ -> mapOf("result" to "x") })
    assertTrue(tool.records.isEmpty())
  }

  @Test
  fun onAttach_sets_execution_context_and_forwards_to_delegate() {
    var forwarded: ToolExecutionContext? = null
    val tool =
      RecordingRunIntentTool(execute = { _, _ -> emptyMap() }, attach = { forwarded = it })
    val context = ToolExecutionContext(taskId = "subagent-tool")
    tool.onAttach(context)
    assertSame(context, tool.executionContext)
    assertSame(context, forwarded)
  }
}
