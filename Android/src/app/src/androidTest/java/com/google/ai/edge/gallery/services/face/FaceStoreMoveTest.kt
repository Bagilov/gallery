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

package com.google.ai.edge.gallery.services.face

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Instrumented checks for moving individual faces between person collections. */
@RunWith(AndroidJUnit4::class)
class FaceStoreMoveTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val dbName = "test_face_move.db"
  private lateinit var store: FaceStore

  @Before
  fun setUp() {
    context.deleteDatabase(dbName)
    store = FaceStore(context, dbName)
  }

  @After
  fun tearDown() {
    store.close()
    context.deleteDatabase(dbName)
  }

  private fun addFace(mediaId: String, collectionId: Long, embedding: FloatArray): String {
    store.recordMedia(mediaId, "content://media/$mediaId", "$mediaId.jpg", 1000, "", 100, 1)
    return store.insertFace(
      mediaId,
      0,
      FaceEmbedding(FaceBox(0f, 0f, 1f, 1f), 0.9f, embedding),
      collectionId,
    )
  }

  @Test
  fun moveFaces_recomputesBothCentroids_andDeletesEmptiedSource() {
    val source = store.createCollection("Source", floatArrayOf(1f, 0f))
    val target = store.createCollection("Target", floatArrayOf(0f, 1f))
    val first = addFace("m1", source, floatArrayOf(1f, 0f))
    val second = addFace("m2", source, floatArrayOf(1f, 0f))
    addFace("m3", target, floatArrayOf(0f, 1f))

    val result = store.moveFaces(listOf(first), target)
    assertTrue(result, result.startsWith("succeeded"))
    var states = store.collectionStates().associateBy { it.id }
    assertEquals(1, states.getValue(source).count)
    assertEquals(2, states.getValue(target).count)
    assertEquals(
      1f,
      FaceClusterer.cosine(states.getValue(source).centroid, floatArrayOf(1f, 0f)),
      1e-4f,
    )
    val expectedTarget =
      FaceClusterer.centroidOf(listOf(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)))
    assertEquals(
      1f,
      FaceClusterer.cosine(states.getValue(target).centroid, expectedTarget),
      1e-4f,
    )

    val secondResult = store.moveFaces(listOf(second), target)
    assertTrue(secondResult, secondResult.startsWith("succeeded"))
    states = store.collectionStates().associateBy { it.id }
    assertNull(states[source])
    assertEquals(3, states.getValue(target).count)
  }

  @Test
  fun moveFacesToNew_createsPersonWithSelectedFacesOnly() {
    val source = store.createCollection("", floatArrayOf(1f, 0f))
    val other = store.createCollection("Other", floatArrayOf(0f, 1f))
    val first = addFace("m1", source, floatArrayOf(1f, 0f))
    val second = addFace("m2", source, floatArrayOf(1f, 0f))
    addFace("m3", other, floatArrayOf(0f, 1f))

    val result = store.moveFacesToNew(listOf(first, second))
    assertTrue(result, result.startsWith("succeeded"))
    val states = store.collectionStates()
    assertNull(states.firstOrNull { it.id == source })
    assertNotNull(states.firstOrNull { it.id == other && it.count == 1 })
    val created = states.filter { it.id != other }
    assertEquals(1, created.size)
    assertEquals(2, created.single().count)
    assertEquals(
      1f,
      FaceClusterer.cosine(created.single().centroid, floatArrayOf(1f, 0f)),
      1e-4f,
    )
  }

  @Test
  fun moveFaces_rejectsUnknownIdsWithoutChangingCollections() {
    val source = store.createCollection("Source", floatArrayOf(1f, 0f))
    val target = store.createCollection("Target", floatArrayOf(0f, 1f))
    addFace("m1", source, floatArrayOf(1f, 0f))

    val missing = store.moveFaces(listOf("missing#0"), target)
    assertTrue(missing, missing.startsWith("failed"))
    val badTarget = store.moveFaces(listOf("m1#0"), 9999L)
    assertTrue(badTarget, badTarget.startsWith("failed"))
    val sameTarget = store.moveFaces(listOf("m1#0"), source)
    assertTrue(sameTarget, sameTarget.startsWith("failed"))

    val states = store.collectionStates().associateBy { it.id }
    assertEquals(1, states.getValue(source).count)
    assertEquals(0, states.getValue(target).count)
  }
}
