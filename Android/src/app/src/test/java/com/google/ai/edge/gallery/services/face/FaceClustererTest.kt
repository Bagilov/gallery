package com.google.ai.edge.gallery.services.face

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceClustererTest {
  @Test
  fun cosine_isOneForIdenticalAndZeroForOrthogonal() {
    val a = floatArrayOf(1f, 0f)
    val b = floatArrayOf(0f, 1f)
    assertEquals(1f, FaceClusterer.cosine(a, a), 1e-5f)
    assertEquals(0f, FaceClusterer.cosine(a, b), 1e-5f)
  }

  @Test
  fun centroidOf_normalizesMeanAndIgnoresMismatchedDim() {
    val centroid =
      FaceClusterer.centroidOf(
        listOf(floatArrayOf(1f, 0f), floatArrayOf(1f, 0f), floatArrayOf(9f))
      )
    assertEquals(1f, centroid[0], 1e-5f)
    assertEquals(0f, centroid[1], 1e-5f)
  }

  @Test
  fun mergedCentroid_movesTowardsNewFaceAndStaysNormalized() {
    val old = floatArrayOf(1f, 0f)
    val merged = FaceClusterer.mergedCentroid(old, 3, floatArrayOf(0f, 1f))
    assertTrue(merged[0] > merged[1])
    assertEquals(1f, FaceClusterer.cosine(merged, merged), 1e-4f)
  }

  @Test
  fun bestMatch_respectsThresholdAndExclusions() {
    val clusterer = FaceClusterer(threshold = 0.4f)
    val states =
      listOf(
        CollectionState(1, floatArrayOf(1f, 0f), 5),
        CollectionState(2, floatArrayOf(0.7f, 0.7f), 2),
      )
    val best = clusterer.bestMatch(floatArrayOf(1f, 0f), states)
    assertNotNull(best)
    assertEquals(1L, best!!.id)
    assertEquals(2L, clusterer.bestMatch(floatArrayOf(1f, 0f), states, excludeIds = setOf(1L))?.id)
    assertNull(clusterer.bestMatch(floatArrayOf(-1f, 0f), states))
  }

  @Test
  fun mergeCentroids_weightsByMemberCounts() {
    val a = CollectionState(1, floatArrayOf(1f, 0f), 3)
    val b = CollectionState(2, floatArrayOf(0f, 1f), 1)
    val merged = FaceClusterer.mergeCentroids(a, b)
    assertTrue(merged[0] > merged[1])
  }
}
