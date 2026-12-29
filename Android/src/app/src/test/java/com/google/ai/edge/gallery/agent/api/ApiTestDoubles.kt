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
import com.google.ai.edge.gallery.proto.AccessTokenData
import com.google.ai.edge.gallery.proto.ApiProviderProto
import com.google.ai.edge.gallery.proto.BenchmarkResult
import com.google.ai.edge.gallery.proto.Cutout
import com.google.ai.edge.gallery.proto.ImportedModel
import com.google.ai.edge.gallery.proto.Skill
import com.google.ai.edge.gallery.proto.Theme
import com.google.ai.edge.gallery.tools.ToolDefinition
import com.google.ai.edge.gallery.tools.ToolExecutionContext
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam

/** In-memory DataStoreRepository fake for unit tests. */
class FakeDataStoreRepository : DataStoreRepository {
  val secrets = mutableMapOf<String, String>()
  val safTrees = mutableMapOf<String, String>()
  val apiProviders = mutableListOf<ApiProviderProto>()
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
    apiProviders.removeAll { it.id == provider.id }
    apiProviders.add(provider)
  }
  override fun readApiProviders(): List<ApiProviderProto> = apiProviders.toList()
  override fun deleteApiProvider(id: String) { apiProviders.removeAll { it.id == id } }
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

/** Minimal tool definition used to exercise schema generation and direct invocation. */
class TestToolSet : ToolDefinition {
  override val alwaysAllow: Boolean = true
  override var executionContext: ToolExecutionContext? = null
  val invocations = mutableListOf<String>()

  @Tool(description = "Echo the text back, optionally uppercased.")
  fun echoText(
    @ToolParam(description = "Text to echo.") text: String,
    @ToolParam(description = "Uppercase the result.") loud: Boolean,
  ): Map<String, String> {
    invocations.add("$text|$loud")
    return mapOf("status" to "succeeded", "result" to if (loud) text.uppercase() else text)
  }

  @Tool(description = "Join tags with a pipe.")
  fun joinTags(@ToolParam(description = "Tags to join.") tags: List<String>): String =
    tags.joinToString("|")

  @Tool(description = "Return a constant greeting.")
  fun greet(): String = "hello"
}