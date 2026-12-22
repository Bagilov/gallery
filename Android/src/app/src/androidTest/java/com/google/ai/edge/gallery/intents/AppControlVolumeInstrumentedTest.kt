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

import android.content.Context
import android.media.AudioManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device checks for the volume capability and media app routing added to fix the "open Yandex
 * Music at 10% volume" bottleneck: set_volume must really change STREAM_MUSIC, and play_media must
 * launch a named app instead of always searching YouTube. Runs on the emulator without any model.
 */
@RunWith(AndroidJUnit4::class)
class AppControlVolumeInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
  private val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
  private var originalIndex = 0

  private fun handle(action: String, parameters: String): String =
    runBlocking {
      IntentHandler.handleAction(context, action, parameters, requestPermission = { false })
    }

  private fun currentIndex(): Int = audio.getStreamVolume(AudioManager.STREAM_MUSIC)

  @Before
  fun saveVolume() {
    originalIndex = currentIndex()
  }

  @After
  fun restoreVolume() {
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, originalIndex, 0)
  }

  @Test
  fun set_volume_changes_media_stream_to_percent() {
    val result = handle("set_volume", """{"percent":10}""")
    assertTrue(result, result.startsWith("succeeded"))
    assertTrue(result, result.contains("media volume"))
    assertEquals(volumeIndex(10, max), currentIndex())
  }

  @Test
  fun set_volume_clamps_above_hundred_to_max() {
    val result = handle("set_volume", """{"percent":150}""")
    assertTrue(result, result.startsWith("succeeded"))
    assertEquals(max, currentIndex())
  }

  @Test
  fun set_volume_zero_mutes_media_stream() {
    val result = handle("set_volume", """{"percent":0}""")
    assertTrue(result, result.startsWith("succeeded"))
    assertEquals(0, currentIndex())
  }

  @Test
  fun set_volume_invalid_parameters_fail() {
    val result = handle("set_volume", "{}")
    assertTrue(result, result.startsWith("failed"))
  }

  private val musicPackage = "com.google.android.apps.youtube.music"

  /** The installed launcher label (e.g. "YT Music"), used as the query so routing is tested fairly. */
  private fun musicLabel(): String {
    val pm = context.packageManager
    return pm.getApplicationInfo(musicPackage, 0).loadLabel(pm).toString()
  }

  @Test
  fun play_media_launches_named_app_instead_of_youtube_search() {
    assumeTrue(
      "YouTube Music not installed on this device",
      context.packageManager.getLaunchIntentForPackage(musicPackage) != null,
    )
    val result = handle("play_media", """{"query":"${musicLabel()}"}""")
    assertTrue(result, result.contains("opened $musicPackage"))
  }

  @Test
  fun play_media_applies_optional_volume() {
    assumeTrue(
      "YouTube Music not installed on this device",
      context.packageManager.getLaunchIntentForPackage(musicPackage) != null,
    )
    val result = handle("play_media", """{"query":"${musicLabel()}","volume":20}""")
    assertTrue(result, result.contains("media volume"))
    assertEquals(volumeIndex(20, max), currentIndex())
  }

  @Test
  fun play_media_song_query_falls_back_to_search_not_app_launch() {
    val result = handle("play_media", """{"query":"bohemian rhapsody"}""")
    assertTrue(result, result.startsWith("succeeded"))
    assertTrue(result, !result.contains("opened "))
  }
}
