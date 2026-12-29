package com.google.ai.edge.gallery.services.face

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceBackupMatcherTest {
  private fun person(name: String, vararg values: Float) =
    FaceBackupPerson(name, locked = false, hidden = false, centroid = floatArrayOf(*values))

  @Test
  fun match_returnsOneToOneBestScoresAboveThreshold() {
    val backups =
      listOf(
        person("Mom", 1f, 0f),
        person("Dad", 0f, 1f),
        person("SameAsMom", 0.999f, 0.001f),
      )
    val currents =
      listOf(
        CollectionState(10, floatArrayOf(1f, 0f), 3),
        CollectionState(11, floatArrayOf(0f, 1f), 2),
      )
    val matches = FaceBackupMatcher.match(backups, currents)
    assertEquals(2, matches.size)
    assertEquals(setOf(10L, 11L), matches.map { it.collectionId }.toSet())
    assertEquals(2, matches.map { it.backupIndex }.distinct().size)
    val mom = matches.first { it.collectionId == 10L }
    assertEquals(0, mom.backupIndex)
  }

  @Test
  fun match_dropsLowSimilarityPairs() {
    val backups = listOf(person("Stranger", 0f, 1f))
    val currents = listOf(CollectionState(10, floatArrayOf(1f, 0f), 3))
    assertTrue(FaceBackupMatcher.match(backups, currents).isEmpty())
  }

  @Test
  fun pendingKey_isStableAndDiffersByPerson() {
    val a = FaceBackupMatcher.pendingKey(person("Mom", 1f, 0f))
    val b = FaceBackupMatcher.pendingKey(person("Mom", 1f, 0f))
    val c = FaceBackupMatcher.pendingKey(person("Dad", 1f, 0f))
    assertEquals(a, b)
    assertNotEquals(a, c)
  }
}
