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

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiCompatibleTransportTest {
  @Test
  fun buildRequestBody_serializes_all_message_roles() {
    val messages =
      listOf(
        ApiMessage.System("be helpful"),
        ApiMessage.User("hi"),
        ApiMessage.Assistant(
          "calling",
          listOf(ApiToolCall("call_1", "echo_text", """{"text":"x"}""")),
        ),
        ApiMessage.ToolResult("call_1", "echo_text", "result"),
      )
    val body = OpenAiCompatibleTransport.buildRequestBody(messages, emptyList())
    assertTrue(body.get("stream").asBoolean)
    val array = body.getAsJsonArray("messages")
    assertEquals(4, array.size())
    assertEquals("system", array[0].asJsonObject.get("role").asString)
    assertEquals("user", array[1].asJsonObject.get("role").asString)
    val assistant = array[2].asJsonObject
    assertEquals("assistant", assistant.get("role").asString)
    val call = assistant.getAsJsonArray("tool_calls")[0].asJsonObject
    assertEquals("call_1", call.get("id").asString)
    assertEquals("echo_text", call.getAsJsonObject("function").get("name").asString)
    val toolMessage = array[3].asJsonObject
    assertEquals("tool", toolMessage.get("role").asString)
    assertEquals("call_1", toolMessage.get("tool_call_id").asString)
  }

  @Test
  fun buildRequestBody_includes_function_tools() {
    val tools =
      listOf(ApiToolSchema("echo_text", "Echo text.", """{"type":"object","properties":{}}"""))
    val body = OpenAiCompatibleTransport.buildRequestBody(emptyList(), tools)
    val tool = body.getAsJsonArray("tools")[0].asJsonObject
    assertEquals("function", tool.get("type").asString)
    assertEquals("echo_text", tool.getAsJsonObject("function").get("name").asString)
    assertEquals(
      "object",
      tool.getAsJsonObject("function").getAsJsonObject("parameters").get("type").asString,
    )
  }

  @Test
  fun buildRequestBody_omits_tools_when_empty() {
    val body = OpenAiCompatibleTransport.buildRequestBody(listOf(ApiMessage.User("hi")), emptyList())
    assertTrue(body.get("tools") == null)
  }

  @Test
  fun parseApiError_extracts_error_message() {
    val message =
      OpenAiCompatibleTransport.parseApiError(
        """{"error":{"message":"Invalid API key","type":"auth"}}""",
        401,
      )
    assertEquals("Invalid API key", message)
  }

  @Test
  fun parseApiError_falls_back_to_http_code() {
    assertEquals("API HTTP 500", OpenAiCompatibleTransport.parseApiError("not json", 500))
  }
}