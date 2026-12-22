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

import com.google.ai.edge.gallery.data.DataStoreRepository
import com.google.ai.edge.gallery.proto.ApiProviderProto
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Configuration of one external API model provider (OpenAI-compatible endpoint). */
data class ApiProviderConfig(
  val id: String,
  val displayName: String,
  val baseUrl: String,
  val apiKey: String,
  val model: String,
  val dialect: String = "openai",
) {
  fun toProto(): ApiProviderProto =
    ApiProviderProto.newBuilder()
      .setId(id)
      .setDisplayName(displayName)
      .setBaseUrl(baseUrl)
      .setApiKey(apiKey)
      .setModel(model)
      .setDialect(dialect)
      .build()

  companion object {
    fun fromProto(proto: ApiProviderProto): ApiProviderConfig =
      ApiProviderConfig(
        id = proto.id,
        displayName = proto.displayName,
        baseUrl = proto.baseUrl,
        apiKey = proto.apiKey,
        model = proto.model,
        dialect = proto.dialect.ifEmpty { "openai" },
      )
  }
}

/** One chat message in the provider-neutral format. */
sealed interface ApiMessage {
  data class System(val text: String) : ApiMessage

  data class User(val text: String) : ApiMessage

  data class Assistant(val text: String, val toolCalls: List<ApiToolCall> = emptyList()) : ApiMessage

  data class ToolResult(val toolCallId: String, val toolName: String, val content: String) : ApiMessage
}

/** A tool call requested by the model. */
data class ApiToolCall(val id: String, val name: String, val argumentsJson: String)

/** JSON-schema description of a tool published to the API. */
data class ApiToolSchema(val name: String, val description: String, val parametersJson: String)

/** Streaming events produced by a chat transport. */
sealed interface ApiStreamEvent {
  data class TextDelta(val text: String) : ApiStreamEvent

  data class ToolCalls(val calls: List<ApiToolCall>) : ApiStreamEvent

  data class Failed(val message: String) : ApiStreamEvent

  data object Completed : ApiStreamEvent
}

/**
 * Holds the user-configured API providers and the currently active one. When a provider is
 * active, the agent chat routes inference through the external API instead of the on-device
 * model (see the routing executor).
 */
@Singleton
class ApiProviderRegistry @Inject constructor(private val dataStoreRepository: DataStoreRepository) {
  private val _providers = MutableStateFlow(readAll())
  val providers: StateFlow<List<ApiProviderConfig>> = _providers.asStateFlow()

  private val _activeProviderId =
    MutableStateFlow(
      dataStoreRepository.readActiveApiProviderId().takeIf { saved ->
        saved.isNotEmpty() && _providers.value.any { it.id == saved }
      }
    )
  val activeProviderId: StateFlow<String?> = _activeProviderId.asStateFlow()

  val activeProvider: ApiProviderConfig?
    get() = _providers.value.find { it.id == _activeProviderId.value }

  fun refresh() {
    _providers.value = readAll()
  }

  fun save(config: ApiProviderConfig) {
    dataStoreRepository.saveApiProvider(config.toProto())
    refresh()
  }

  fun delete(id: String) {
    dataStoreRepository.deleteApiProvider(id)
    if (_activeProviderId.value == id) _activeProviderId.value = null
    refresh()
  }

  fun activate(id: String?) {
    val validId = id?.takeIf { candidate -> _providers.value.any { it.id == candidate } }
    _activeProviderId.value = validId
    dataStoreRepository.saveActiveApiProviderId(validId ?: "")
  }

  private fun readAll(): List<ApiProviderConfig> =
    dataStoreRepository.readApiProviders().map { ApiProviderConfig.fromProto(it) }
}

/** Hilt entry point for composables that need the shared provider registry. */
@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
interface ApiProviderRegistryEntryPoint {
  fun apiProviderRegistry(): ApiProviderRegistry
}