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

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolSchemaGeneratorTest {
  @Test
  fun schemasFor_converts_method_names_to_snake_case() {
    val schemas = ToolSchemaGenerator.schemasFor(listOf(TestToolSet()))
    assertEquals(setOf("echo_text", "join_tags", "greet"), schemas.map { it.name }.toSet())
  }

  @Test
  fun schemasFor_builds_typed_parameter_schema() {
    val schema = ToolSchemaGenerator.schemasFor(listOf(TestToolSet())).first { it.name == "echo_text" }
    val parameters = com.google.gson.JsonParser.parseString(schema.parametersJson).asJsonObject
    assertEquals("object", parameters.get("type").asString)
    val properties = parameters.getAsJsonObject("properties")
    assertEquals("string", properties.getAsJsonObject("text").get("type").asString)
    assertEquals("boolean", properties.getAsJsonObject("loud").get("type").asString)
    assertEquals(
      "Text to echo.",
      properties.getAsJsonObject("text").get("description").asString,
    )
    val required = parameters.getAsJsonArray("required").map { it.asString }
    assertTrue(required.containsAll(listOf("text", "loud")))
  }

  @Test
  fun invoke_passes_typed_arguments_and_returns_json_result() = runBlocking {
    val tool = TestToolSet()
    val result =
      ToolSchemaGenerator.invoke(listOf(tool), "echo_text", """{"text":"hi","loud":true}""")
    assertTrue(result, result.contains("HI"))
    assertEquals(listOf("hi|true"), tool.invocations)
  }

  @Test
  fun invoke_applies_defaults_for_missing_optional_arguments() = runBlocking {
    val tool = TestToolSet()
    val result = ToolSchemaGenerator.invoke(listOf(tool), "echo_text", """{"text":"hi"}""")
    assertTrue(result, result.contains("hi"))
    assertEquals(listOf("hi|false"), tool.invocations)
  }

  @Test
  fun invoke_serializes_object_argument_for_string_parameter() = runBlocking {
    val tool = TestToolSet()
    val result =
      ToolSchemaGenerator.invoke(
        listOf(tool),
        "echo_text",
        """{"text":{"intent":"install_applet","value":1},"loud":false}""",
      )
    assertTrue(result, result.contains("install_applet"))
    assertEquals(listOf("""{"intent":"install_applet","value":1}|false"""), tool.invocations)
  }

  @Test
  fun invoke_serializes_non_primitive_list_items() = runBlocking {
    val tool = TestToolSet()
    val result =
      ToolSchemaGenerator.invoke(
        listOf(tool),
        "join_tags",
        """{"tags":["a",{"b":1}]}""",
      )
    assertEquals("a|{\"b\":1}", result)
  }

  @Test
  fun invoke_supports_no_argument_tools() = runBlocking {
    val result = ToolSchemaGenerator.invoke(listOf(TestToolSet()), "greet", "{}")
    assertEquals("hello", result)
  }

  @Test
  fun invoke_reports_unknown_tool() = runBlocking {
    val result = ToolSchemaGenerator.invoke(listOf(TestToolSet()), "no_such_tool", "{}")
    assertTrue(result, result.contains("unknown tool"))
  }

  @Test
  fun snakeCase_matches_litert_convention() {
    assertEquals("web_search", ToolSchemaGenerator.snakeCase("webSearch"))
    assertEquals("code_interpreter", ToolSchemaGenerator.snakeCase("codeInterpreter"))
    assertEquals("run_js", ToolSchemaGenerator.snakeCase("runJs"))
  }
}