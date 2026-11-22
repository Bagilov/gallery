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

class ImageGenerationClientTest {
  @Test
  fun parseImageResponse_extracts_inline_base64() {
    val payload =
      ImageGenerationClient.parseImageResponse("""{"data":[{"b64_json":"aGVsbG8="}]}""")
    assertTrue(payload is ImagePayload.InlineBase64)
    assertEquals("aGVsbG8=", (payload as ImagePayload.InlineBase64).value)
  }

  @Test
  fun parseImageResponse_extracts_url_when_no_base64() {
    val payload =
      ImageGenerationClient.parseImageResponse(
        """{"data":[{"url":"https://example.com/img.png"}]}"""
      )
    assertTrue(payload is ImagePayload.RemoteUrl)
    assertEquals("https://example.com/img.png", (payload as ImagePayload.RemoteUrl).value)
  }

  @Test
  fun parseImageResponse_throws_on_api_error() {
    val error =
      runCatching {
          ImageGenerationClient.parseImageResponse(
            """{"error":{"message":"Invalid API key"}}"""
          )
        }
        .exceptionOrNull()
    assertTrue(error is IllegalStateException)
    assertEquals("Invalid API key", error?.message)
  }

  @Test
  fun parseImageResponse_throws_when_data_missing() {
    val error =
      runCatching { ImageGenerationClient.parseImageResponse("""{"data":[]}""") }.exceptionOrNull()
    assertTrue(error is IllegalStateException)
  }

  @Test
  fun parseImageResponse_throws_when_entry_has_neither_field() {
    val error =
      runCatching { ImageGenerationClient.parseImageResponse("""{"data":[{}]}""") }.exceptionOrNull()
    assertTrue(error is IllegalStateException)
  }
}