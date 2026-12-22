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
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parsing of the OpenAI `/models` payload used by the connection probe. */
class ApiConnectionCheckTest {

  @Test
  fun parseModelIds_reads_ids_from_data_array() {
    val json = """{"object":"list","data":[{"id":"a"},{"id":"b"}]}"""
    assertEquals(listOf("a", "b"), ApiConnectionCheck.parseModelIds(json))
  }

  @Test
  fun parseModelIds_ignores_entries_without_id() {
    val json = """{"data":[{"id":"a"},{"name":"no-id"},{"id":5}]}"""
    assertEquals(listOf("a"), ApiConnectionCheck.parseModelIds(json))
  }

  @Test
  fun parseModelIds_returns_empty_for_garbage() {
    assertTrue(ApiConnectionCheck.parseModelIds("not json").isEmpty())
    assertTrue(ApiConnectionCheck.parseModelIds("{}").isEmpty())
  }
}
