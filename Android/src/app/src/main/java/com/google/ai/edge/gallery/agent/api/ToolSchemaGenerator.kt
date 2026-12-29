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

import com.google.ai.edge.gallery.tools.ToolDefinition
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.reflect.KParameter
import kotlin.reflect.KType
import kotlin.reflect.full.callSuspendBy
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.jvm.isAccessible

/**
 * Bridges Gallery [ToolDefinition]s to external chat APIs: generates JSON tool schemas from the
 * LiteRT-LM `@Tool`/`@ToolParam` annotations and invokes tool methods directly, without the
 * LiteRT-LM ToolManager (which only exists for on-device inference).
 *
 * Tool names follow the LiteRT-LM convention: camelCase method names become snake_case.
 */
object ToolSchemaGenerator {
  private val GSON = Gson()

  /** Builds API tool schemas for every @Tool method of the given tool definitions. */
  fun schemasFor(tools: List<ToolDefinition>): List<ApiToolSchema> =
    tools.flatMap { tool ->
      tool::class.memberFunctions.mapNotNull { function ->
        val annotation = function.findAnnotation<Tool>() ?: return@mapNotNull null
        val properties = JsonObject()
        val required = com.google.gson.JsonArray()
        for (parameter in function.parameters.filter { it.kind == KParameter.Kind.VALUE }) {
          val description = parameter.findAnnotation<ToolParam>()?.description ?: ""
          properties.add(parameter.name, typeSchema(parameter.type, description))
          required.add(parameter.name)
        }
        val parameters =
          JsonObject().apply {
            addProperty("type", "object")
            add("properties", properties)
            add("required", required)
          }
        ApiToolSchema(
          name = snakeCase(function.name),
          description = annotation.description,
          parametersJson = parameters.toString(),
        )
      }
    }

  /** Invokes a tool by its snake_case name; returns the textual tool result. */
  suspend fun invoke(tools: List<ToolDefinition>, name: String, argumentsJson: String): String {
    val arguments =
      runCatching { JsonParser.parseString(argumentsJson.ifEmpty { "{}" }).asJsonObject }
        .getOrDefault(JsonObject())
    for (tool in tools) {
      val function =
        tool::class.memberFunctions.find {
          it.findAnnotation<Tool>() != null && snakeCase(it.name) == name
        } ?: continue
      function.isAccessible = true
      val callArguments = mutableMapOf<KParameter, Any?>()
      for (parameter in function.parameters) {
        when (parameter.kind) {
          KParameter.Kind.INSTANCE -> callArguments[parameter] = tool
          KParameter.Kind.VALUE -> {
            val element = arguments.get(parameter.name)
            if (element == null || element.isJsonNull) {
              if (!parameter.isOptional) {
                callArguments[parameter] = defaultFor(parameter.type)
              }
            } else {
              callArguments[parameter] = convert(element, parameter.type)
            }
          }
          else -> {}
        }
      }
      val result =
        if (function.isSuspend) function.callSuspendBy(callArguments)
        else function.callBy(callArguments)
      return resultToString(result)
    }
    return "{\"error\":\"unknown tool: $name\"}"
  }

  /** camelCase -> snake_case (LiteRT-LM tool naming convention). */
  internal fun snakeCase(name: String): String =
    name.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase()

  private fun typeSchema(type: KType, description: String): JsonObject {
    val classifier = type.classifier
    val schema =
      JsonObject().apply {
        when (classifier) {
          Int::class, Long::class -> addProperty("type", "integer")
          Boolean::class -> addProperty("type", "boolean")
          Double::class, Float::class -> addProperty("type", "number")
          List::class -> {
            addProperty("type", "array")
            add("items", JsonObject().apply { addProperty("type", "string") })
          }
          else -> addProperty("type", "string")
        }
        if (description.isNotEmpty()) addProperty("description", description)
      }
    return schema
  }

  private fun convert(element: JsonElement, type: KType): Any? {
    return when (type.classifier) {
      Int::class -> element.asInt
      Long::class -> element.asLong
      Boolean::class -> element.asBoolean
      Double::class -> element.asDouble
      Float::class -> element.asFloat
      List::class ->
        if (element.isJsonArray) element.asJsonArray.map { it.toArgumentString() }
        else listOf(element.toArgumentString())
      else -> element.toArgumentString()
    }
  }

  /**
   * Converts a value for a string-typed tool parameter. Some OpenAI-compatible models emit a
   * JSON object/array for parameters described as a JSON string (e.g. `run_intent`'s `parameters`).
   * `JsonElement.asString` throws `UnsupportedOperationException("JsonObject")` for non-primitives,
   * so serialize such values back to JSON text instead of failing the whole agent turn.
   */
  private fun JsonElement.toArgumentString(): String =
    if (isJsonPrimitive) asString else toString()

  private fun defaultFor(type: KType): Any? =
    when (type.classifier) {
      Int::class -> 0
      Long::class -> 0L
      Boolean::class -> false
      Double::class -> 0.0
      Float::class -> 0.0f
      List::class -> emptyList<String>()
      else -> ""
    }

  private fun resultToString(result: Any?): String =
    when (result) {
      null -> ""
      is String -> result
      is Map<*, *> -> GSON.toJson(result)
      else -> result.toString()
    }
}