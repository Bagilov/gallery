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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReleaseTest {
  @Test
  fun compareVersions_handles_numeric_and_prerelease() {
    assertTrue(compareVersions("1.2.0", "1.1.9")!! > 0)
    assertEquals(0, compareVersions("1.2.0", "v1.2.0"))
    assertTrue(compareVersions("1.2.0", "1.2.0-rc1")!! > 0)
    assertTrue(compareVersions("1.2.0-rc1", "1.2.0-rc2")!! < 0)
    assertNull(compareVersions("1.2", "1.2.0"))
  }

  @Test
  fun parseReleases_skips_non_version_tags() {
    val json =
      """
      [
        {"tag_name":"gallery-filesystem-debug","name":"debug","prerelease":true,"html_url":"u0"},
        {"tag_name":"v1.3.0","name":"1.3.0","prerelease":false,"html_url":"u1"},
        {"tag_name":"1.2.5","name":"1.2.5","prerelease":true,"html_url":"u2"}
      ]
      """
        .trimIndent()
    val releases = parseReleases(json)
    assertEquals(listOf("1.3.0", "1.2.5"), releases.map { it.version })
    assertEquals("u1", releases.first().pageUrl)
  }

  @Test
  fun selectUpdate_prefers_stable_over_newer_prerelease() {
    val releases =
      listOf(
        ReleaseInfo("1.3.0", "v1.3.0", "1.3.0", false, "u"),
        ReleaseInfo("1.4.0-rc1", "v1.4.0-rc1", "rc", true, "u"),
      )
    assertEquals("1.3.0", selectUpdate("1.2.1", releases)?.version)
  }

  @Test
  fun selectUpdate_falls_back_to_newest_prerelease() {
    val releases = listOf(ReleaseInfo("1.4.0-rc1", "v1.4.0-rc1", "rc", true, "u"))
    assertEquals("1.4.0-rc1", selectUpdate("1.2.1", releases)?.version)
  }

  @Test
  fun parseReleases_picks_apk_asset() {
    val json =
      """
      [
        {"tag_name":"v1.3.0","name":"1.3.0","prerelease":false,"html_url":"u1",
         "assets":[{"name":"notes.txt","browser_download_url":"t"},
                   {"name":"gallery-1.3.0.apk","browser_download_url":"https://dl/apk"}]}
      ]
      """
        .trimIndent()
    val release = parseReleases(json).single()
    assertEquals("https://dl/apk", release.apkUrl)
    assertEquals("gallery-1.3.0.apk", release.apkName)
  }

  @Test
  fun parseReleases_apk_fields_are_null_without_asset() {
    val json =
      """[{"tag_name":"v1.3.0","name":"1.3.0","prerelease":false,"html_url":"u1","assets":[]}]"""
    val release = parseReleases(json).single()
    assertNull(release.apkUrl)
    assertNull(release.apkName)
  }

  @Test
  fun selectUpdate_returns_null_when_current_is_latest() {
    val releases = listOf(ReleaseInfo("1.2.1", "v1.2.1", "1.2.1", false, "u"))
    assertNull(selectUpdate("1.2.1", releases))
  }
}
