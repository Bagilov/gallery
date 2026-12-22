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

package com.google.ai.edge.gallery.updates

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Instrumented check that GitHub releases are fetched and expose an APK asset for in-app update. */
@RunWith(AndroidJUnit4::class)
class UpdateCheckInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun check_finds_newer_release_with_apk_asset() = runBlocking {
    val result = UpdateChecker.check(context, "1.0.0", force = true)
    assumeTrue("network unavailable: ${result.error}", result.error == null)
    assertTrue("expected a newer release, latest=${result.latest}", result.updateAvailable)
    assertNotNull("release info missing", result.release)
    assertNotNull("release must expose an APK asset", result.release?.apkUrl)
  }
}
