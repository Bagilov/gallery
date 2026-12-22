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

package com.google.ai.edge.gallery

import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for the pure deep-link builder used by share-in / process-text routing. */
class ShareInHandlerTest {
  @Test
  fun buildDeepLink_targets_agent_chat_task() {
    val link = ShareInHandler.buildAgentChatDeepLink("hello")
    assertTrue(link.startsWith("com.google.ai.edge.gallery://llm_agent_chat/?query="))
  }

  @Test
  fun buildDeepLink_round_trips_spaces_and_unicode() {
    val query = "объясни этот текст budget 500 EUR"
    val link = ShareInHandler.buildAgentChatDeepLink(query)
    val encoded = link.substringAfter("?query=")
    assertEquals(query, URLDecoder.decode(encoded, "UTF-8"))
  }

  @Test
  fun buildDeepLink_encodes_ampersand_and_equals() {
    val link = ShareInHandler.buildAgentChatDeepLink("a=1&b=2")
    val encoded = link.substringAfter("?query=")
    assertTrue(!encoded.contains("&"))
    assertEquals("a=1&b=2", URLDecoder.decode(encoded, "UTF-8"))
  }

  @Test
  fun buildDeepLink_uses_percent20_for_spaces() {
    val link = ShareInHandler.buildAgentChatDeepLink("two words")
    assertTrue(link.contains("%20"))
    assertTrue(!link.substringAfter("?query=").contains("+"))
  }
}