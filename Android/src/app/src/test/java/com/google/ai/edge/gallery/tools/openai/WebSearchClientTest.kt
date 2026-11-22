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

package com.google.ai.edge.gallery.tools.openai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchClientTest {
  @Test
  fun parseDuckDuckGo_returns_abstract_and_topics() {
    val body =
      """
      {"Heading":"Kotlin","AbstractText":"A programming language.","AbstractURL":"https://kotlinlang.org",
       "RelatedTopics":[{"Text":"Kotlin (programming language) - A modern language.","FirstURL":"https://duckduckgo.com/kotlin"}]}
      """
        .trimIndent()
    val results = WebSearchClient.parseDuckDuckGo(body, "kotlin", 5)
    assertEquals(2, results.size)
    assertEquals("Kotlin", results[0].title)
    assertEquals("https://kotlinlang.org", results[0].url)
    assertEquals("Kotlin (programming language)", results[1].title)
  }

  @Test
  fun parseDuckDuckGo_skips_topic_groups_and_nulls() {
    val body =
      """
      {"Heading":null,"AbstractText":"","RelatedTopics":[
        {"Name":"Group","Topics":[{"Text":"inner","FirstURL":"https://x"}]},
        {"Text":"Real result - desc","FirstURL":"https://y"}]}
      """
        .trimIndent()
    val results = WebSearchClient.parseDuckDuckGo(body, "q", 5)
    assertEquals(1, results.size)
    assertEquals("Real result", results[0].title)
  }

  @Test
  fun parseDuckDuckGo_respects_limit() {
    val topics =
      (1..10).joinToString(",") { """{"Text":"t$it","FirstURL":"https://x/$it"}""" }
    val results = WebSearchClient.parseDuckDuckGo("""{"RelatedTopics":[$topics]}""", "q", 3)
    assertEquals(3, results.size)
  }

  @Test
  fun parseDuckDuckGo_empty_response_yields_no_results() {
    assertTrue(WebSearchClient.parseDuckDuckGo("{}", "q", 3).isEmpty())
  }

  @Test
  fun parseWikipedia_strips_html_and_builds_urls() {
    val body =
      """
      {"query":{"search":[{"title":"Kotlin","snippet":"A <b>language</b>."}]}}
      """
        .trimIndent()
    val results = WebSearchClient.parseWikipedia(body, 5)
    assertEquals(1, results.size)
    assertEquals("A language.", results[0].snippet)
    assertEquals("https://en.wikipedia.org/wiki/Kotlin", results[0].url)
  }

  @Test
  fun parseWikipedia_handles_missing_query() {
    assertTrue(WebSearchClient.parseWikipedia("{}", 5).isEmpty())
  }
}