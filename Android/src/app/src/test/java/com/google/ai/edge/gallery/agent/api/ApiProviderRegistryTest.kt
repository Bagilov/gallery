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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Registry behavior backing the model picker's API section: save, activate, delete, refresh. */
class ApiProviderRegistryTest {

  private fun config(id: String, model: String = "m-$id"): ApiProviderConfig =
    ApiProviderConfig(
      id = id,
      displayName = "Provider $id",
      baseUrl = "https://example.invalid/v1",
      apiKey = "k",
      model = model,
    )

  @Test
  fun save_exposes_provider_in_state() {
    val registry = ApiProviderRegistry(FakeDataStoreRepository())
    registry.save(config("p1"))
    assertEquals(listOf("p1"), registry.providers.value.map { it.id })
    assertEquals("m-p1", registry.providers.value.single().model)
  }

  @Test
  fun save_replaces_provider_with_same_id() {
    val registry = ApiProviderRegistry(FakeDataStoreRepository())
    registry.save(config("p1", model = "old"))
    registry.save(config("p1", model = "new"))
    assertEquals(1, registry.providers.value.size)
    assertEquals("new", registry.providers.value.single().model)
  }

  @Test
  fun activate_selects_provider_and_null_clears_it() {
    val registry = ApiProviderRegistry(FakeDataStoreRepository())
    registry.save(config("p1"))
    registry.activate("p1")
    assertEquals("p1", registry.activeProviderId.value)
    assertEquals("p1", registry.activeProvider?.id)
    registry.activate(null)
    assertNull(registry.activeProviderId.value)
    assertNull(registry.activeProvider)
  }

  @Test
  fun activate_unknown_id_is_ignored() {
    val registry = ApiProviderRegistry(FakeDataStoreRepository())
    registry.activate("missing")
    assertNull(registry.activeProviderId.value)
    assertNull(registry.activeProvider)
  }

  @Test
  fun activate_persists_across_registry_instances() {
    val repository = FakeDataStoreRepository()
    val first = ApiProviderRegistry(repository)
    first.save(config("p1"))
    first.activate("p1")
    val second = ApiProviderRegistry(repository)
    assertEquals("p1", second.activeProviderId.value)
    assertEquals("p1", second.activeProvider?.id)
    second.activate(null)
    assertEquals("", repository.activeApiProviderId)
  }

  @Test
  fun delete_active_provider_clears_activation() {
    val registry = ApiProviderRegistry(FakeDataStoreRepository())
    registry.save(config("p1"))
    registry.activate("p1")
    registry.delete("p1")
    assertNull(registry.activeProviderId.value)
    assertEquals(emptyList<ApiProviderConfig>(), registry.providers.value)
  }

  @Test
  fun delete_other_provider_keeps_activation() {
    val registry = ApiProviderRegistry(FakeDataStoreRepository())
    registry.save(config("p1"))
    registry.save(config("p2"))
    registry.activate("p1")
    registry.delete("p2")
    assertEquals("p1", registry.activeProviderId.value)
    assertEquals(listOf("p1"), registry.providers.value.map { it.id })
  }

  @Test
  fun refresh_reloads_providers_from_repository() {
    val repository = FakeDataStoreRepository()
    val registry = ApiProviderRegistry(repository)
    assertEquals(emptyList<ApiProviderConfig>(), registry.providers.value)
    registry.save(config("p1"))
    val other = ApiProviderRegistry(repository)
    assertEquals(listOf("p1"), other.providers.value.map { it.id })
  }
}