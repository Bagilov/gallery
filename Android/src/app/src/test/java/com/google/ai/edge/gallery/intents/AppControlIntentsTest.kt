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

/**
 * Unit tests for the pure app-control URI builders and parsers. No Android context is needed: the
 * functions return URI strings and resolve matches, so navigation/app-launch logic is verified on
 * the JVM.
 */
class AppControlIntentsTest {
  @Test
  fun parseCoordinates_valid_pair() {
    assertEquals(55.75 to 37.62, parseCoordinates("55.75,37.62"))
    assertEquals(55.75 to 37.62, parseCoordinates(" 55.75 , 37.62 "))
  }

  @Test
  fun parseCoordinates_rejects_non_coordinates() {
    assertNull(parseCoordinates("Red Square, Moscow"))
    assertNull(parseCoordinates("55.75"))
    assertNull(parseCoordinates("91.0,37.62"))
    assertNull(parseCoordinates("55.75,181.0"))
    assertNull(parseCoordinates(""))
  }

  @Test
  fun googleNavigationMode_maps_human_modes() {
    assertEquals("d", googleNavigationMode("drive"))
    assertEquals("w", googleNavigationMode("walk"))
    assertEquals("t", googleNavigationMode("transit"))
    assertEquals("b", googleNavigationMode("bike"))
    assertEquals("r", googleNavigationMode("two_wheeler"))
    assertEquals("d", googleNavigationMode("DRIVE"))
    assertEquals("d", googleNavigationMode("unknown"))
  }

  @Test
  fun googleNavigationUri_encodes_destination_and_mode() {
    assertEquals(
      "google.navigation:q=Red+Square%2C+Moscow&mode=d",
      googleNavigationUri("Red Square, Moscow", "drive"),
    )
    assertEquals("google.navigation:q=55.75%2C37.62&mode=w", googleNavigationUri("55.75,37.62", "walk"))
  }

  @Test
  fun yandexNaviUri_builds_route_from_coordinates() {
    assertEquals(
      "yandexnavi://build_route_on_map?lat_to=55.75&lon_to=37.62",
      yandexNaviUri(55.75, 37.62),
    )
  }

  @Test
  fun yandexMapsSearchUri_encodes_text() {
    assertEquals("yandexmaps://maps.yandex.ru/?text=Red+Square", yandexMapsSearchUri("Red Square"))
  }

  @Test
  fun twoGisSearchUri_encodes_text() {
    assertEquals("dgis://2gis.ru/search/Red+Square", twoGisSearchUri("Red Square"))
  }

  @Test
  fun geoUri_uses_coordinates_when_present() {
    assertEquals("geo:55.75,37.62?q=55.75,37.62", geoUri("55.75,37.62"))
    assertEquals("geo:0,0?q=Red+Square", geoUri("Red Square"))
  }

  @Test
  fun navigationUri_routes_by_provider() {
    val coords = 55.75 to 37.62
    assertEquals(
      googleNavigationUri("Moscow", "drive"),
      navigationUri("Moscow", "drive", "google", coords),
    )
    assertEquals(yandexNaviUri(55.75, 37.62), navigationUri("Moscow", "drive", "yandex_navi", coords))
    assertEquals(
      yandexMapsSearchUri("Moscow"),
      navigationUri("Moscow", "drive", "yandex_navi", null),
    )
    assertEquals(yandexMapsSearchUri("Moscow"), navigationUri("Moscow", "drive", "yandex_maps", null))
    assertEquals(twoGisSearchUri("Moscow"), navigationUri("Moscow", "drive", "2gis", null))
    assertEquals(geoUri("Moscow"), navigationUri("Moscow", "drive", "auto", null))
  }

  @Test
  fun navigationTargetPackage_maps_scheme_to_owner() {
    assertEquals(
      "com.google.android.apps.maps",
      navigationTargetPackage("google.navigation:q=Moscow&mode=d"),
    )
    assertEquals(
      "ru.yandex.yandexnavi",
      navigationTargetPackage("yandexnavi://build_route_on_map?lat_to=55.75&lon_to=37.62"),
    )
    assertEquals("ru.yandex.yandexmaps", navigationTargetPackage("yandexmaps://maps.yandex.ru/?text=x"))
    assertEquals("ru.dublgis.dgismobile", navigationTargetPackage("dgis://2gis.ru/search/x"))
    assertNull(navigationTargetPackage("geo:0,0?q=Moscow"))
  }

  @Test
  fun matchApp_exact_package() {
    val apps = listOf(AppCandidate("ru.yandex.yandexnavi", "Навигатор"))
    assertEquals("ru.yandex.yandexnavi", matchApp(apps, "ru.yandex.yandexnavi"))
  }

  @Test
  fun matchApp_exact_label_case_insensitive() {
    val apps = listOf(AppCandidate("ru.yandex.yandexnavi", "Navigator"))
    assertEquals("ru.yandex.yandexnavi", matchApp(apps, "navigator"))
  }

  @Test
  fun matchApp_label_contains_query() {
    val apps = listOf(AppCandidate("com.google.android.apps.maps", "Google Maps"))
    assertEquals("com.google.android.apps.maps", matchApp(apps, "maps"))
  }

  @Test
  fun matchApp_query_contains_label() {
    val apps = listOf(AppCandidate("ru.yandex.yandexnavi", "Навигатор"))
    assertEquals("ru.yandex.yandexnavi", matchApp(apps, "yandex навигатор"))
  }

  @Test
  fun matchApp_no_match_or_empty_returns_null() {
    val apps = listOf(AppCandidate("ru.yandex.yandexnavi", "Навигатор"))
    assertNull(matchApp(apps, "spotify"))
    assertNull(matchApp(apps, "  "))
    assertNull(matchApp(emptyList(), "maps"))
  }

  @Test
  fun normalizeHttpUrl_adds_scheme_and_keeps_http() {
    assertEquals("https://example.com", normalizeHttpUrl("example.com"))
    assertEquals("http://example.com", normalizeHttpUrl("http://example.com"))
    assertEquals("https://example.com", normalizeHttpUrl("https://example.com"))
  }

  @Test
  fun normalizeHttpUrl_rejects_empty_and_non_http_scheme() {
    assertNull(normalizeHttpUrl(""))
    assertNull(normalizeHttpUrl("   "))
    assertNull(normalizeHttpUrl("file:///sdcard/x"))
    assertNull(normalizeHttpUrl("intent://evil"))
  }

  @Test
  fun searchUrls_encode_query() {
    assertEquals("https://www.google.com/search?q=hello+world", webSearchUrl("hello world"))
    assertEquals(
      "https://www.youtube.com/results?search_query=hello+world",
      youTubeSearchUrl("hello world"),
    )
  }

  @Test
  fun dialUri_strips_whitespace_and_keeps_plus() {
    assertEquals("tel:+79991234567", dialUri("+7 999 123 45 67"))
    assertEquals("tel:+79991234567", dialUri("+79991234567"))
  }
}
