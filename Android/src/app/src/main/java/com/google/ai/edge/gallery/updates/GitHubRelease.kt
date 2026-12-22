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

import com.google.gson.JsonParser

/** Minimal release info needed for update checks (same conventions as the clamshell updater). */
data class ReleaseInfo(
  val version: String,
  val tag: String,
  val name: String,
  val prerelease: Boolean,
  val pageUrl: String,
  /** Direct download URL of the `.apk` asset attached to the release, when present. */
  val apkUrl: String? = null,
  /** File name of the APK asset. */
  val apkName: String? = null,
)

data class ParsedVersion(
  val major: Int,
  val minor: Int,
  val patch: Int,
  val prerelease: String,
)

private val VERSION_RE =
  Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)(?:-([0-9A-Za-z.-]+))?(?:\\+([0-9A-Za-z.-]+))?$")

/** Parses an optional `v` prefixed semver string; null when it is not a version. */
fun parseVersion(text: String): ParsedVersion? {
  val match = VERSION_RE.matchEntire(text.trim()) ?: return null
  return ParsedVersion(
    major = match.groupValues[1].toIntOrNull() ?: return null,
    minor = match.groupValues[2].toIntOrNull() ?: return null,
    patch = match.groupValues[3].toIntOrNull() ?: return null,
    prerelease = match.groupValues[4],
  )
}

/** Normalized version without the `v` prefix or build metadata; null for non-version tags. */
fun normalizeVersion(tag: String): String? {
  val parsed = parseVersion(tag) ?: return null
  val base = "${parsed.major}.${parsed.minor}.${parsed.patch}"
  return if (parsed.prerelease.isNotEmpty()) "$base-${parsed.prerelease}" else base
}

/** Compares two semver strings: negative, zero or positive; null when either is not a version. */
fun compareVersions(left: String, right: String): Int? {
  val a = parseVersion(left) ?: return null
  val b = parseVersion(right) ?: return null
  val core = compareValuesBy(a, b, { it.major }, { it.minor }, { it.patch })
  if (core != 0) return core
  return when {
    a.prerelease.isEmpty() && b.prerelease.isEmpty() -> 0
    a.prerelease.isEmpty() -> 1
    b.prerelease.isEmpty() -> -1
    else -> compareValues(a.prerelease, b.prerelease)
  }
}

/** Parses the GitHub releases payload; entries with non-version tags are skipped. */
fun parseReleases(json: String): List<ReleaseInfo> =
  runCatching {
    JsonParser.parseString(json).asJsonArray.mapNotNull { element ->
      val obj = element.asJsonObject
      val tag = obj.get("tag_name")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
      val version = normalizeVersion(tag) ?: return@mapNotNull null
      val apkAsset =
        runCatching {
            obj.getAsJsonArray("assets").map { it.asJsonObject }.firstOrNull { asset ->
              asset.get("name")?.takeIf { it.isJsonPrimitive }?.asString
                ?.endsWith(".apk", ignoreCase = true) == true
            }
          }
          .getOrNull()
      ReleaseInfo(
        version = version,
        tag = tag,
        name = obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: tag,
        prerelease = obj.get("prerelease")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
        pageUrl = obj.get("html_url")?.takeIf { it.isJsonPrimitive }?.asString ?: "",
        apkUrl =
          apkAsset?.get("browser_download_url")?.takeIf { it.isJsonPrimitive }?.asString,
        apkName = apkAsset?.get("name")?.takeIf { it.isJsonPrimitive }?.asString,
      )
    }
  }.getOrDefault(emptyList())

/**
 * Picks the release to offer for [current]: newer than current, preferring a stable release and
 * falling back to the newest pre-release when only pre-releases exist.
 */
fun selectUpdate(current: String, releases: List<ReleaseInfo>): ReleaseInfo? {
  val newer =
    releases.filter { release ->
      val cmp = compareVersions(release.version, current)
      cmp != null && cmp > 0
    }
  if (newer.isEmpty()) return null
  val stable = newer.filter { !it.prerelease }
  val pool = if (stable.isNotEmpty()) stable else newer
  return pool.maxWithOrNull { a, b -> compareVersions(a.version, b.version) ?: 0 }
}
