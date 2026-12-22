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

import com.squareup.moshi.JsonClass
import java.net.URLEncoder

/**
 * Pure, Android-free builders and parsers behind the app-control intents (navigate_to, open_app,
 * dial_phone, open_url, search_web, play_media). They produce URI strings and resolve matches so the
 * logic is unit-testable on the JVM; [AppControlHandler] wraps them with real Intents at the system
 * boundary. Keeping them free of android.net.Uri/android.content.Intent lets the tests run without
 * Robolectric.
 */

@JsonClass(generateAdapter = true)
data class NavigateToParams(
  val destination: String,
  val mode: String = "drive",
  val provider: String = "auto",
)

@JsonClass(generateAdapter = true) data class OpenAppParams(val app: String)

@JsonClass(generateAdapter = true) data class DialPhoneParams(val phone_number: String)

@JsonClass(generateAdapter = true) data class OpenUrlParams(val url: String)

@JsonClass(generateAdapter = true) data class SearchWebParams(val query: String)

@JsonClass(generateAdapter = true)
data class PlayMediaParams(
  val query: String,
  val provider: String = "auto",
  val volume: Int? = null,
)

@JsonClass(generateAdapter = true) data class SetVolumeParams(val percent: Int)

/** A launchable application discovered through the PackageManager, used for name-based matching. */
data class AppCandidate(val packageName: String, val label: String)

/** Clamps a volume percentage to 0..100 and maps it onto a stream index in 0..[maxIndex]. */
fun volumeIndex(percent: Int, maxIndex: Int): Int {
  if (maxIndex <= 0) return 0
  val clamped = percent.coerceIn(0, 100)
  return Math.round(clamped / 100.0 * maxIndex).toInt().coerceIn(0, maxIndex)
}

/** Maps a stream index back to a 0..100 percentage so results report the volume actually reached. */
fun volumePercent(index: Int, maxIndex: Int): Int =
  if (maxIndex <= 0) 0 else Math.round(index * 100.0 / maxIndex).toInt().coerceIn(0, 100)

/**
 * Matches a media query to an installed app when the query names an app (exact package, exact label,
 * or label containing the query). Unlike [matchApp] it never matches on "query contains label", so a
 * song search that merely mentions an app is not turned into launching that app.
 */
fun mediaAppMatch(candidates: List<AppCandidate>, query: String): String? {
  val q = query.trim()
  if (q.isEmpty()) return null
  val lower = q.lowercase()
  return candidates.firstOrNull { it.packageName.equals(q, ignoreCase = true) }?.packageName
    ?: candidates.firstOrNull { it.label.equals(q, ignoreCase = true) }?.packageName
    ?: candidates.firstOrNull { it.label.lowercase().contains(lower) }?.packageName
}

internal fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

/** Parses a "lat,lon" destination into a coordinate pair, or null when it is not valid coordinates. */
fun parseCoordinates(destination: String): Pair<Double, Double>? {
  val parts = destination.split(",").map { it.trim() }
  if (parts.size != 2) return null
  val lat = parts[0].toDoubleOrNull() ?: return null
  val lon = parts[1].toDoubleOrNull() ?: return null
  if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
  return lat to lon
}

/** Maps a human travel mode to the single-character mode used by Google Maps navigation. */
fun googleNavigationMode(mode: String): String =
  when (mode.trim().lowercase()) {
    "walk", "walking", "w" -> "w"
    "transit", "public", "t" -> "t"
    "bike", "bicycle", "cycling", "b" -> "b"
    "two_wheeler", "motorcycle", "scooter", "r" -> "r"
    else -> "d"
  }

fun googleNavigationUri(destination: String, mode: String): String =
  "google.navigation:q=${urlEncode(destination)}&mode=${googleNavigationMode(mode)}"

fun yandexNaviUri(lat: Double, lon: Double): String =
  "yandexnavi://build_route_on_map?lat_to=$lat&lon_to=$lon"

fun yandexMapsSearchUri(destination: String): String =
  "yandexmaps://maps.yandex.ru/?text=${urlEncode(destination)}"

fun twoGisSearchUri(destination: String): String = "dgis://2gis.ru/search/${urlEncode(destination)}"

/** Universal geo: URI that opens a map-app chooser; uses coordinates when the destination is lat,lon. */
fun geoUri(destination: String): String {
  val coords = parseCoordinates(destination)
  return if (coords != null) {
    "geo:${coords.first},${coords.second}?q=${coords.first},${coords.second}"
  } else {
    "geo:0,0?q=${urlEncode(destination)}"
  }
}

/**
 * Builds the navigation URI for an explicit provider. [coords] must be supplied for yandex_navi to
 * build a route directly; without coordinates it falls back to a Yandex Maps place search.
 */
fun navigationUri(
  destination: String,
  mode: String,
  provider: String,
  coords: Pair<Double, Double>?,
): String =
  when (provider) {
    "google" -> googleNavigationUri(destination, mode)
    "yandex_navi" ->
      if (coords != null) yandexNaviUri(coords.first, coords.second)
      else yandexMapsSearchUri(destination)
    "yandex_maps" -> yandexMapsSearchUri(destination)
    "2gis" -> twoGisSearchUri(destination)
    else -> geoUri(destination)
  }

/**
 * Maps a navigation URI scheme to its owning app package so the route opens directly instead of
 * showing a chooser dialog. Returns null for the universal geo: scheme (a chooser is appropriate).
 */
fun navigationTargetPackage(uri: String): String? =
  when {
    uri.startsWith("google.navigation:") -> "com.google.android.apps.maps"
    uri.startsWith("yandexnavi://") -> "ru.yandex.yandexnavi"
    uri.startsWith("yandexmaps://") -> "ru.yandex.yandexmaps"
    uri.startsWith("dgis://") -> "ru.dublgis.dgismobile"
    else -> null
  }

/**
 * Resolves an app name or package to a package name: exact package, exact label, label containing the
 * query, then query containing the label (for verbose requests like "yandex navigator").
 */
fun matchApp(candidates: List<AppCandidate>, query: String): String? {
  val q = query.trim()
  if (q.isEmpty()) return null
  candidates.firstOrNull { it.packageName.equals(q, ignoreCase = true) }?.let {
    return it.packageName
  }
  candidates.firstOrNull { it.label.equals(q, ignoreCase = true) }?.let {
    return it.packageName
  }
  val lower = q.lowercase()
  candidates.firstOrNull { it.label.lowercase().contains(lower) }?.let {
    return it.packageName
  }
  candidates
    .firstOrNull { it.label.length >= 3 && lower.contains(it.label.lowercase()) }
    ?.let {
      return it.packageName
    }
  return null
}

/** Normalizes a user URL to http(s); returns null for empty input or a non-http scheme. */
fun normalizeHttpUrl(url: String): String? {
  val trimmed = url.trim()
  if (trimmed.isEmpty()) return null
  val lower = trimmed.lowercase()
  if (lower.startsWith("http://") || lower.startsWith("https://")) return trimmed
  if (lower.contains("://")) return null
  return "https://$trimmed"
}

fun webSearchUrl(query: String): String = "https://www.google.com/search?q=${urlEncode(query)}"

fun youTubeSearchUrl(query: String): String =
  "https://www.youtube.com/results?search_query=${urlEncode(query)}"

/** Builds a tel: URI, stripping whitespace so the dialer receives a clean number. */
fun dialUri(phoneNumber: String): String = "tel:${phoneNumber.filterNot { it.isWhitespace() }}"
