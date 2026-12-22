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

import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

private const val TAG = "AGOpenAiTransport"
private const val CONNECT_TIMEOUT_MS = 20_000
private const val READ_TIMEOUT_MS = 300_000
private const val MAX_ATTEMPTS = 3
private const val RETRY_BACKOFF_MS = 500L

/**
 * Provider-neutral chat transport (the oh-my-pi `streamFn` abstraction): the agent loop depends
 * only on this interface, so dialects and fakes plug in without touching the loop.
 */
interface ChatApiTransport {
  fun stream(messages: List<ApiMessage>, tools: List<ApiToolSchema>): Flow<ApiStreamEvent>
}

/**
 * Streaming transport for OpenAI-compatible `/chat/completions` endpoints (OpenAI, OpenRouter,
 * vLLM, llama.cpp server, LM Studio, …).
 */
class OpenAiCompatibleTransport(private val config: ApiProviderConfig) : ChatApiTransport {

  /** Streams one chat completion turn, emitting text deltas and accumulated tool calls. */
  override fun stream(messages: List<ApiMessage>, tools: List<ApiToolSchema>): Flow<ApiStreamEvent> =
    flow {
        val body = buildRequestBody(messages, tools).apply { addProperty("model", config.model) }
        var attempt = 0
        var emitted = false
        while (true) {
          attempt++
          var connection: HttpURLConnection? = null
          try {
            connection = openConnection(body)
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
              val errorBody =
                connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
              emit(ApiStreamEvent.Failed(parseApiError(errorBody, code)))
              return@flow
            }
            val pendingToolCalls = mutableMapOf<Int, PendingToolCall>()
            connection.inputStream.bufferedReader().useLines { lines ->
              for (line in lines) {
                if (!line.startsWith("data:")) continue
                val payload = line.removePrefix("data:").trim()
                if (payload == "[DONE]") break
                val chunk =
                  runCatching { JsonParser.parseString(payload).asJsonObject }.getOrNull()
                    ?: continue
                val choice = chunk.getAsJsonArray("choices")?.firstOrNull()?.asJsonObject ?: continue
                val delta = choice.getAsJsonObject("delta") ?: continue
                delta.get("content")?.takeIf { it.isJsonPrimitive }?.asString?.let {
                  if (it.isNotEmpty()) {
                    emitted = true
                    emit(ApiStreamEvent.TextDelta(it))
                  }
                }
                delta.getAsJsonArray("tool_calls")?.forEach { element ->
                  accumulateToolCall(element.asJsonObject, pendingToolCalls)
                }
              }
            }
            if (pendingToolCalls.isNotEmpty()) {
              val calls =
                pendingToolCalls.toSortedMap().values.map {
                  ApiToolCall(id = it.id, name = it.name, argumentsJson = it.arguments.toString())
                }
              emitted = true
              emit(ApiStreamEvent.ToolCalls(calls))
            }
            emit(ApiStreamEvent.Completed)
            return@flow
          } catch (e: Exception) {
            if (shouldRetry(emitted, attempt, e)) {
              Log.w(TAG, "transient stream failure (attempt $attempt), retrying", e)
              delay(RETRY_BACKOFF_MS * attempt)
              continue
            }
            Log.e(TAG, "stream failed", e)
            emit(ApiStreamEvent.Failed(e.message ?: "API stream failed"))
            return@flow
          } finally {
            connection?.disconnect()
          }
        }
      }
      .flowOn(Dispatchers.IO)

  private fun openConnection(body: JsonObject): HttpURLConnection {
    val url = URL(config.baseUrl.trimEnd('/') + "/chat/completions")
    val connection = url.openConnection() as HttpURLConnection
    connection.requestMethod = "POST"
    connection.connectTimeout = CONNECT_TIMEOUT_MS
    connection.readTimeout = READ_TIMEOUT_MS
    connection.doOutput = true
    connection.setRequestProperty("Content-Type", "application/json")
    connection.setRequestProperty("Accept", "text/event-stream")
    // Fresh connection per turn: a pooled keep-alive socket closed by the peer during a long tool
    // run otherwise aborts the next request with "Software caused connection abort".
    connection.setRequestProperty("Connection", "close")
    if (config.apiKey.isNotEmpty()) {
      connection.setRequestProperty("Authorization", "Bearer ${config.apiKey}")
    }
    connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
    return connection
  }

  private class PendingToolCall(var id: String, var name: String, val arguments: StringBuilder)

  private fun accumulateToolCall(fragment: JsonObject, pending: MutableMap<Int, PendingToolCall>) {
    val index = fragment.get("index")?.asInt ?: 0
    val pendingCall = pending.getOrPut(index) { PendingToolCall("", "", StringBuilder()) }
    fragment.get("id")?.takeIf { it.isJsonPrimitive }?.asString?.let { pendingCall.id = it }
    val function = fragment.getAsJsonObject("function") ?: return
    function.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.let { pendingCall.name += it }
    function.get("arguments")?.takeIf { it.isJsonPrimitive }?.asString?.let {
      pendingCall.arguments.append(it)
    }
  }

  companion object {
    /** Builds the chat completions request body; exposed for unit tests. */
    internal fun buildRequestBody(messages: List<ApiMessage>, tools: List<ApiToolSchema>): JsonObject {
      val messagesArray = JsonArray()
      for (message in messages) {
        messagesArray.add(serializeMessage(message))
      }
      val body =
        JsonObject().apply {
          addProperty("stream", true)
          add("messages", messagesArray)
        }
      if (tools.isNotEmpty()) {
        val toolsArray = JsonArray()
        for (tool in tools) {
          val function =
            JsonObject().apply {
              addProperty("name", tool.name)
              addProperty("description", tool.description)
              add("parameters", JsonParser.parseString(tool.parametersJson))
            }
          toolsArray.add(
            JsonObject().apply {
              addProperty("type", "function")
              add("function", function)
            }
          )
        }
        body.add("tools", toolsArray)
      }
      return body
    }

    private fun serializeMessage(message: ApiMessage): JsonObject =
      when (message) {
        is ApiMessage.System ->
          JsonObject().apply {
            addProperty("role", "system")
            addProperty("content", message.text)
          }
        is ApiMessage.User ->
          JsonObject().apply {
            addProperty("role", "user")
            addProperty("content", message.text)
          }
        is ApiMessage.Assistant ->
          JsonObject().apply {
            addProperty("role", "assistant")
            addProperty("content", message.text)
            if (message.toolCalls.isNotEmpty()) {
              val calls = JsonArray()
              for (call in message.toolCalls) {
                calls.add(
                  JsonObject().apply {
                    addProperty("id", call.id)
                    addProperty("type", "function")
                    add(
                      "function",
                      JsonObject().apply {
                        addProperty("name", call.name)
                        addProperty("arguments", call.argumentsJson)
                      },
                    )
                  }
                )
              }
              add("tool_calls", calls)
            }
          }
        is ApiMessage.ToolResult ->
          JsonObject().apply {
            addProperty("role", "tool")
            addProperty("tool_call_id", message.toolCallId)
            addProperty("content", message.content)
          }
      }

    /**
     * Whether a failed attempt may be retried: only transient network [IOException]s, only before
     * any content was emitted (so retries never duplicate tokens), and only within [MAX_ATTEMPTS].
     */
    internal fun shouldRetry(emitted: Boolean, attempt: Int, error: Throwable): Boolean =
      !emitted && attempt < MAX_ATTEMPTS && error is IOException

    /** Extracts a human-readable API error message; exposed for unit tests. */
    internal fun parseApiError(body: String, httpCode: Int): String {
      val message =
        runCatching {
            JsonParser.parseString(body).asJsonObject.getAsJsonObject("error")?.get("message")
              ?.asString
          }
          .getOrNull()
      return message ?: "API HTTP $httpCode"
    }
  }
}