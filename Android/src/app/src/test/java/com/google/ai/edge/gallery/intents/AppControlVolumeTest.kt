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

package com.google.ai.edge.gallery.intents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Unit tests for the pure volume math and media app-name routing behind set_volume/play_media. */
class AppControlVolumeTest {
  @Test
  fun volumeIndex_maps_percent_to_stream_index() {
    assertEquals(0, volumeIndex(0, 15))
    assertEquals(2, volumeIndex(10, 15))
    assertEquals(8, volumeIndex(50, 15))
    assertEquals(15, volumeIndex(100, 15))
  }

  @Test
  fun volumeIndex_clamps_out_of_range_percent() {
    assertEquals(15, volumeIndex(150, 15))
    assertEquals(0, volumeIndex(-10, 15))
  }

  @Test
  fun volumeIndex_zero_max_returns_zero() {
    assertEquals(0, volumeIndex(50, 0))
  }

  @Test
  fun volumePercent_maps_index_back_to_percent() {
    assertEquals(100, volumePercent(15, 15))
    assertEquals(0, volumePercent(0, 15))
    assertEquals(13, volumePercent(2, 15))
  }

  @Test
  fun volumePercent_zero_max_returns_zero() {
    assertEquals(0, volumePercent(5, 0))
  }

  @Test
  fun mediaAppMatch_matches_exact_label_case_insensitive() {
    val apps = listOf(AppCandidate("ru.yandex.music", "Яндекс Музыка"))
    assertEquals("ru.yandex.music", mediaAppMatch(apps, "яндекс музыка"))
  }

  @Test
  fun mediaAppMatch_matches_label_containing_query() {
    val apps = listOf(AppCandidate("com.google.android.apps.youtube.music", "YouTube Music"))
    assertEquals("com.google.android.apps.youtube.music", mediaAppMatch(apps, "YouTube Music"))
  }

  @Test
  fun mediaAppMatch_matches_exact_package() {
    val apps = listOf(AppCandidate("ru.yandex.music", "Яндекс Музыка"))
    assertEquals("ru.yandex.music", mediaAppMatch(apps, "ru.yandex.music"))
  }

  @Test
  fun mediaAppMatch_does_not_match_when_query_only_mentions_app() {
    val apps = listOf(AppCandidate("com.google.android.youtube", "YouTube"))
    assertNull(mediaAppMatch(apps, "play YouTube videos"))
  }

  @Test
  fun mediaAppMatch_song_title_does_not_match_an_app() {
    val apps =
      listOf(
        AppCandidate("ru.yandex.music", "Яндекс Музыка"),
        AppCandidate("com.google.android.apps.youtube.music", "YouTube Music"),
      )
    assertNull(mediaAppMatch(apps, "bohemian rhapsody"))
  }

  @Test
  fun mediaAppMatch_empty_query_returns_null() {
    val apps = listOf(AppCandidate("ru.yandex.music", "Яндекс Музыка"))
    assertNull(mediaAppMatch(apps, "  "))
  }
}
