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

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.media.AudioManager
import android.provider.MediaStore
import android.util.Log
import androidx.core.net.toUri
import com.squareup.moshi.Moshi
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * System boundary for the app-control intents: turns the pure URI builders in [AppControlIntents]
 * into real Android Intents and launches them. These actions open other apps via deep links
 * (navigation routes, dialer, browser, media) and need no accessibility service, so they work for
 * both the local tool worker and the API orchestrator through `runIntent`.
 */
object AppControlHandler {
  private const val TAG = "AppControlHandler"
  private const val PKG_YANDEX_NAVI = "ru.yandex.yandexnavi"
  private const val PKG_YANDEX_MAPS = "ru.yandex.yandexmaps"
  private const val PKG_GOOGLE_MAPS = "com.google.android.apps.maps"
  private const val PKG_2GIS = "ru.dublgis.dgismobile"
  private const val PKG_YOUTUBE = "com.google.android.youtube"
  private val KNOWN_PROVIDERS = setOf("google", "yandex_navi", "yandex_maps", "2gis", "geo")
  private val moshi = Moshi.Builder().build()

  /** Opens a navigator with a route to the destination (address text or "lat,lon"). */
  suspend fun navigateTo(context: Context, parameters: String): String {
    val params =
      parse(NavigateToParams::class.java, parameters)
        ?: return "failed: invalid navigate_to parameters"
    if (params.destination.isBlank()) return "failed: destination is empty"
    var coords = parseCoordinates(params.destination)
    val provider = resolveNavigationProvider(context, params.provider, coords != null)
    if (provider == "yandex_navi" && coords == null) {
      coords = geocode(context, params.destination)
    }
    val uri = navigationUri(params.destination, params.mode, provider, coords)
    val result = launchView(context, uri, "navigate_to", navigationTargetPackage(uri))
    if (result.startsWith("failed") && provider != "geo") {
      return launchView(context, geoUri(params.destination), "navigate_to")
    }
    return result
  }

  /** Launches an app by package name or by a human-readable name resolved against installed apps. */
  fun openApp(context: Context, parameters: String): String {
    val params =
      parse(OpenAppParams::class.java, parameters) ?: return "failed: invalid open_app parameters"
    val query = params.app.trim()
    if (query.isEmpty()) return "failed: app is empty"
    val pm = context.packageManager
    val packageName =
      if (query.contains('.') && pm.getLaunchIntentForPackage(query) != null) query
      else
        matchApp(launchableApps(pm), query) ?: return "failed: app not found: $query"
    val launch =
      pm.getLaunchIntentForPackage(packageName)
        ?: return "failed: app not launchable: $packageName"
    return try {
      launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(launch)
      "succeeded: launched $packageName"
    } catch (e: Exception) {
      Log.e(TAG, "open_app failed for $packageName", e)
      "failed: ${e.message ?: "could not launch $packageName"}"
    }
  }

  /** Opens the dialer pre-filled with a number (ACTION_DIAL, no CALL_PHONE permission required). */
  fun dialPhone(context: Context, parameters: String): String {
    val params =
      parse(DialPhoneParams::class.java, parameters)
        ?: return "failed: invalid dial_phone parameters"
    if (params.phone_number.isBlank()) return "failed: phone_number is empty"
    return try {
      val intent =
        Intent(Intent.ACTION_DIAL, dialUri(params.phone_number).toUri())
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(intent)
      "succeeded: dialing ${params.phone_number}"
    } catch (e: Exception) {
      Log.e(TAG, "dial_phone failed", e)
      "failed: ${e.message ?: "no dialer available"}"
    }
  }

  /** Opens an http(s) URL in the default browser; non-http schemes are rejected. */
  fun openUrl(context: Context, parameters: String): String {
    val params =
      parse(OpenUrlParams::class.java, parameters) ?: return "failed: invalid open_url parameters"
    val url = normalizeHttpUrl(params.url) ?: return "failed: invalid or non-http url: ${params.url}"
    return launchView(context, url, "open_url")
  }

  /** Runs a web search via the system search activity, falling back to a browser search URL. */
  fun searchWeb(context: Context, parameters: String): String {
    val params =
      parse(SearchWebParams::class.java, parameters)
        ?: return "failed: invalid search_web parameters"
    if (params.query.isBlank()) return "failed: query is empty"
    val search =
      Intent(Intent.ACTION_WEB_SEARCH)
        .putExtra(SearchManager.QUERY, params.query)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
      if (search.resolveActivity(context.packageManager) != null) {
        context.startActivity(search)
        "succeeded: web search '${params.query}'"
      } else {
        launchView(context, webSearchUrl(params.query), "search_web")
      }
    } catch (e: Exception) {
      Log.e(TAG, "search_web failed", e)
      launchView(context, webSearchUrl(params.query), "search_web")
    }
  }

  /**
   * Opens the media target named by the query and optionally sets the media volume. When the query
   * names an installed app (e.g. "Yandex Music") that app is launched directly; otherwise it falls
   * back to a YouTube/music search. The optional [PlayMediaParams.volume] is a 0..100 percentage.
   */
  fun playMedia(context: Context, parameters: String): String {
    val raw =
      parse(PlayMediaParams::class.java, parameters)
        ?: return "failed: invalid play_media parameters"
    if (raw.query.isBlank()) return "failed: query is empty"
    val params = raw.copy(provider = raw.provider.trim().lowercase(Locale.ROOT).ifEmpty { "auto" })
    val launched = launchMediaTarget(context, params)
    val launchedOk = launched.startsWith("succeeded")
    val volumeNote =
      params.volume?.let { percent ->
        val applied = applyVolume(context, percent)
        when {
          applied == null -> "; volume not applied"
          launchedOk -> "; media volume $applied"
          else -> "; media volume $applied (volume changed, but the app did not launch)"
        }
      } ?: ""
    return launched + volumeNote
  }

  /** Sets the media (STREAM_MUSIC) volume to a percentage of the device maximum. */
  fun setVolume(context: Context, parameters: String): String {
    val params =
      parse(SetVolumeParams::class.java, parameters)
        ?: return "failed: invalid set_volume parameters"
    val applied = applyVolume(context, params.percent)
      ?: return "failed: could not set media volume"
    return "succeeded: media volume $applied"
  }

  private fun launchMediaTarget(context: Context, params: PlayMediaParams): String {
    val pm = context.packageManager
    if (params.provider == "auto") {
      val appPackage = mediaAppMatch(launchableApps(pm), params.query)
      val launch = appPackage?.let { pm.getLaunchIntentForPackage(it) }
      if (appPackage != null && launch != null) {
        return try {
          launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          context.startActivity(launch)
          "succeeded: opened $appPackage"
        } catch (e: Exception) {
          Log.e(TAG, "play_media app launch failed for $appPackage", e)
          "failed: ${e.message ?: "could not launch $appPackage"}"
        }
      }
    }
    val wantYouTube =
      params.provider == "youtube" ||
        (params.provider == "auto" && isInstalled(context, PKG_YOUTUBE))
    if (wantYouTube) return launchView(context, youTubeSearchUrl(params.query), "play_media")
    val music =
      Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
        .putExtra(SearchManager.QUERY, params.query)
        .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
      if (music.resolveActivity(pm) != null) {
        context.startActivity(music)
        "succeeded: media search '${params.query}'"
      } else {
        launchView(context, youTubeSearchUrl(params.query), "play_media")
      }
    } catch (e: Exception) {
      Log.e(TAG, "play_media failed", e)
      launchView(context, youTubeSearchUrl(params.query), "play_media")
    }
  }

  /** Applies a media volume percentage, returning the truthful "N% (index/max)" reached, or null. */
  private fun applyVolume(context: Context, percent: Int): String? {
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    val index = volumeIndex(percent, max)
    return try {
      audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
      val actual = volumePercent(audio.getStreamVolume(AudioManager.STREAM_MUSIC), max)
      "$actual% ($index/$max)"
    } catch (e: Exception) {
      Log.e(TAG, "set_volume failed", e)
      null
    }
  }

  private fun resolveNavigationProvider(
    context: Context,
    requested: String,
    hasCoords: Boolean,
  ): String {
    if (requested != "auto" && requested in KNOWN_PROVIDERS) return requested
    return when {
      hasCoords && isInstalled(context, PKG_YANDEX_NAVI) -> "yandex_navi"
      isInstalled(context, PKG_GOOGLE_MAPS) -> "google"
      isInstalled(context, PKG_YANDEX_NAVI) -> "yandex_navi"
      isInstalled(context, PKG_YANDEX_MAPS) -> "yandex_maps"
      isInstalled(context, PKG_2GIS) -> "2gis"
      else -> "geo"
    }
  }

  // Sync Geocoder is used because the async GeocodeListener requires API 33 while minSdk is 31.
  @Suppress("DEPRECATION")
  private suspend fun geocode(context: Context, destination: String): Pair<Double, Double>? =
    withContext(Dispatchers.IO) {
      try {
        val address = Geocoder(context, Locale.getDefault()).getFromLocationName(destination, 1)?.firstOrNull()
        if (address == null) null else address.latitude to address.longitude
      } catch (e: Exception) {
        Log.w(TAG, "geocode failed for '$destination'", e)
        null
      }
    }

  private fun launchableApps(pm: PackageManager): List<AppCandidate> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val candidates = mutableListOf<AppCandidate>()
    for (info in pm.queryIntentActivities(intent, 0)) {
      val pkg = info.activityInfo.packageName
      candidates.add(AppCandidate(pkg, info.loadLabel(pm).toString()))
      // Users name apps by their application label ("YouTube Music"), which can differ from the
      // launcher activity label ("YT Music"); index both so name-based routing matches either.
      val appLabel =
        try {
          pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
        } catch (e: Exception) {
          null
        }
      if (appLabel != null) candidates.add(AppCandidate(pkg, appLabel))
    }
    return candidates
  }

  private fun isInstalled(context: Context, packageName: String): Boolean =
    try {
      context.packageManager.getLaunchIntentForPackage(packageName) != null
    } catch (e: Exception) {
      false
    }

  private fun launchView(
    context: Context,
    uri: String,
    label: String,
    targetPackage: String? = null,
  ): String =
    try {
      val intent = Intent(Intent.ACTION_VIEW, uri.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      if (targetPackage != null && isInstalled(context, targetPackage)) {
        intent.setPackage(targetPackage)
      }
      context.startActivity(intent)
      "succeeded: $uri"
    } catch (e: Exception) {
      Log.e(TAG, "$label failed for $uri", e)
      "failed: ${e.message ?: "no app to handle $uri"}"
    }

  private fun <T> parse(type: Class<T>, json: String): T? =
    try {
      moshi.adapter(type).fromJson(json)
    } catch (e: Exception) {
      Log.e(TAG, "failed to parse parameters: $json", e)
      null
    }
}
