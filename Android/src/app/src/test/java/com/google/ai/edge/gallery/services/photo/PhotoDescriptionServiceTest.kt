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

package com.google.ai.edge.gallery.services.photo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoDescriptionServiceTest {
  @Test
  fun embeddingSummary_reports_failure_for_null_or_empty() {
    assertEquals("embedding: EmbeddingGemma failed", PhotoDescriptionService.embeddingSummary(null))
    assertEquals(
      "embedding: EmbeddingGemma failed",
      PhotoDescriptionService.embeddingSummary(floatArrayOf()),
    )
  }

  @Test
  fun embeddingSummary_reports_dimension_and_norm() {
    val summary = PhotoDescriptionService.embeddingSummary(floatArrayOf(3f, 4f))
    assertTrue(summary.contains("dim=2"))
    assertTrue(summary.contains("5.000"))
  }
}
