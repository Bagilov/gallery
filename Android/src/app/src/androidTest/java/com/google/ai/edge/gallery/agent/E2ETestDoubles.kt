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

import com.google.ai.edge.gallery.data.ChatSessionRepository
import com.google.ai.edge.gallery.data.DataStoreRepository
import com.google.ai.edge.gallery.mcp.McpServerState
import com.google.ai.edge.gallery.mcp.McpServersProvider
import com.google.ai.edge.gallery.proto.AccessTokenData
import com.google.ai.edge.gallery.proto.ApiProviderProto
import com.google.ai.edge.gallery.proto.BenchmarkResult
import com.google.ai.edge.gallery.proto.ChatSessionProto
import com.google.ai.edge.gallery.proto.Cutout
import com.google.ai.edge.gallery.proto.ImportedModel
import com.google.ai.edge.gallery.proto.Skill
import com.google.ai.edge.gallery.proto.Theme
import com.google.ai.edge.gallery.skills.SkillsProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** In-memory DataStoreRepository for instrumented agent tests. */
class E2EDataStoreRepository : DataStoreRepository {
  private val secrets = mutableMapOf<String, String>()
  private val safTrees = mutableMapOf<String, String>()
  private val providers = mutableListOf<ApiProviderProto>()
  var activeApiProviderId: String = ""

  override fun saveTextInputHistory(history: List<String>) {}
  override fun readTextInputHistory(): List<String> = emptyList()
  override fun saveTheme(theme: Theme) {}
  override fun readTheme(): Theme = Theme.THEME_UNSPECIFIED
  override fun saveFirebaseAnalytics(enabled: Boolean) {}
  override fun readFirebaseAnalytics(): Boolean = false
  override fun saveSecret(key: String, value: String) { secrets[key] = value }
  override fun readSecret(key: String): String? = secrets[key]
  override fun deleteSecret(key: String) { secrets.remove(key) }
  override fun saveSafTree(name: String, treeUri: String) { safTrees[name] = treeUri }
  override fun readSafTrees(): Map<String, String> = safTrees.toMap()
  override fun deleteSafTree(name: String) { safTrees.remove(name) }
  override fun saveApiProvider(provider: ApiProviderProto) {
    providers.removeAll { it.id == provider.id }
    providers.add(provider)
  }
  override fun readApiProviders(): List<ApiProviderProto> = providers.toList()
  override fun deleteApiProvider(id: String) { providers.removeAll { it.id == id } }
  override fun readActiveApiProviderId(): String = activeApiProviderId
  override fun saveActiveApiProviderId(id: String) { activeApiProviderId = id }
  override fun saveAccessTokenData(accessToken: String, refreshToken: String, expiresAt: Long) {}
  override fun clearAccessTokenData() {}
  override fun readAccessTokenData(): AccessTokenData? = null
  override fun saveImportedModels(importedModels: List<ImportedModel>) {}
  override fun readImportedModels(): List<ImportedModel> = emptyList()
  override fun isTosAccepted(): Boolean = true
  override fun acceptTos() {}
  override fun isGemmaTermsOfUseAccepted(): Boolean = true
  override fun acceptGemmaTermsOfUse() {}
  override fun getHasRunTinyGarden(): Boolean = false
  override fun setHasRunTinyGarden(hasRun: Boolean) {}
  override fun addCutout(cutout: Cutout) {}
  override fun getAllCutouts(): List<Cutout> = emptyList()
  override fun setCutout(newCutout: Cutout) {}
  override fun setCutouts(cutouts: List<Cutout>) {}
  override fun setHasSeenBenchmarkComparisonHelp(seen: Boolean) {}
  override fun getHasSeenBenchmarkComparisonHelp(): Boolean = false
  override fun addBenchmarkResult(result: BenchmarkResult) {}
  override fun getAllBenchmarkResults(): List<BenchmarkResult> = emptyList()
  override fun deleteBenchmarkResult(index: Int) {}
  override fun addSkill(skill: Skill) {}
  override fun setSkills(skills: List<Skill>) {}
  override fun setSkillSelected(skill: Skill, selected: Boolean) {}
  override fun setAllSkillsSelected(selected: Boolean) {}
  override fun getAllSkills(): List<Skill> = emptyList()
  override fun deleteSkill(name: String) {}
  override suspend fun deleteSkills(names: Set<String>) {}
  override fun addViewedPromoId(promoId: String) {}
  override fun removeViewedPromoId(promoId: String) {}
  override fun hasViewedPromo(promoId: String): Boolean = false
}

/** In-memory chat session repository. */
class E2EChatSessionRepository : ChatSessionRepository {
  private val sessions = MutableStateFlow<List<ChatSessionProto>>(emptyList())
  override val chatSessions: Flow<List<ChatSessionProto>> = sessions
  override suspend fun getAllChatSessions(): List<ChatSessionProto> = sessions.value
  override suspend fun saveChatSession(session: ChatSessionProto) {
    sessions.value = sessions.value.filter { it.sessionId != session.sessionId } + session
  }
  override suspend fun deleteChatSession(sessionId: String) {
    sessions.value = sessions.value.filter { it.sessionId != sessionId }
  }
  override suspend fun clearAllChatSessions() { sessions.value = emptyList() }
}

/** Skills provider with no skills (native tools only). */
class E2ESkillsProvider : SkillsProvider {
  override suspend fun loadSkills(defaultDisabledSkills: Set<String>) {}
  override suspend fun getAvailableSkills(): List<Skill> = emptyList()
  override suspend fun loadSkill(skillName: String): Skill? = null
}

/** MCP provider with no connected servers. */
class E2EMcpServersProvider : McpServersProvider {
  override val mcpServers: List<McpServerState> = emptyList()
}