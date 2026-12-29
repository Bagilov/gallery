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

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.google.ai.edge.gallery.services.rag.RagStore

private const val MAX_FACES_PER_MOVE = 5000

private data class FaceLocation(val collectionId: Long, val embedding: FloatArray)

private data class FaceLookup(
  val locations: Map<String, FaceLocation>,
  val missingId: String?,
)

private fun normalizeFaceIds(faceIds: Collection<String>): List<String> =
  faceIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

private fun readFaceLocations(db: SQLiteDatabase, ids: List<String>): FaceLookup {
  val locations = LinkedHashMap<String, FaceLocation>()
  for (id in ids) {
    db.query(
        FaceStore.FACES,
        arrayOf("collection_id", "embedding"),
        "id = ?",
        arrayOf(id),
        null,
        null,
        null,
      )
      .use { c ->
        if (!c.moveToFirst()) return FaceLookup(locations, id)
        locations[id] = FaceLocation(c.getLong(0), RagStore.bytesToFloats(c.getBlob(1)))
      }
  }
  return FaceLookup(locations, null)
}

/** Recomputes source targets after a move; an emptied source collection is deleted. */
private fun recomputeMovedCollections(
  db: SQLiteDatabase,
  collectionIds: Collection<Long>,
  keptId: Long,
) {
  for (id in collectionIds) {
    val embeddings = ArrayList<FloatArray>()
    db.query(
        FaceStore.FACES,
        arrayOf("embedding"),
        "collection_id = ?",
        arrayOf(id.toString()),
        null,
        null,
        null,
      )
      .use { c -> while (c.moveToNext()) embeddings.add(RagStore.bytesToFloats(c.getBlob(0))) }
    if (embeddings.isEmpty()) {
      if (id != keptId) db.delete(FaceStore.COLLECTIONS, "id = ?", arrayOf(id.toString()))
      continue
    }
    val centroid = FaceClusterer.centroidOf(embeddings)
    val values =
      ContentValues().apply {
        put("centroid", RagStore.floatsToBytes(centroid))
        put("dim", centroid.size)
        put("updated_ms", System.currentTimeMillis())
      }
    db.update(FaceStore.COLLECTIONS, values, "id = ?", arrayOf(id.toString()))
  }
}

/**
 * Moves selected faces from one or more collections into the existing [targetId] collection,
 * recomputing both sides' centroids and deleting source collections that become empty.
 */
fun FaceStore.moveFaces(faceIds: Collection<String>, targetId: Long): String {
  val ids = normalizeFaceIds(faceIds)
  if (ids.isEmpty()) return "failed: no face ids given"
  if (ids.size > MAX_FACES_PER_MOVE) {
    return "failed: at most $MAX_FACES_PER_MOVE faces per move (got ${ids.size})"
  }
  if (targetId <= 0) return "failed: target collection id is required (use face_collections)"
  val db = writableDatabase
  val targetName =
    db.query(
        FaceStore.COLLECTIONS,
        arrayOf("name"),
        "id = ?",
        arrayOf(targetId.toString()),
        null,
        null,
        null,
      )
      .use { c -> if (c.moveToFirst()) c.getString(0) else null }
      ?: return "failed: no target collection with id $targetId"
  var moved = 0
  var skipped = 0
  val sources = LinkedHashSet<Long>()
  db.beginTransaction()
  try {
    val lookup = readFaceLocations(db, ids)
    val missing = lookup.missingId
    if (missing != null) return "failed: no face with id $missing"
    val move = ContentValues().apply { put("collection_id", targetId) }
    for (id in ids) {
      val location = lookup.locations.getValue(id)
      if (location.collectionId == targetId) {
        skipped++
        continue
      }
      db.update(FaceStore.FACES, move, "id = ?", arrayOf(id))
      sources.add(location.collectionId)
      moved++
    }
    if (moved == 0) {
      return "failed: selected faces are already in collection $targetId"
    }
    recomputeMovedCollections(db, sources + targetId, targetId)
    db.setTransactionSuccessful()
  } finally {
    db.endTransaction()
  }
  val label = targetName.ifBlank { "Человек $targetId" }.replace("\"", "'")
  val skippedNote = if (skipped > 0) ", skipped=$skipped already there" else ""
  return "succeeded: moved $moved face(s) to collection $targetId \"$label\"$skippedNote"
}

/**
 * Moves selected faces into a new unnamed collection (new person), recomputing the centroid of the
 * new collection and of every source collection that remains non-empty.
 */
fun FaceStore.moveFacesToNew(faceIds: Collection<String>): String {
  val ids = normalizeFaceIds(faceIds)
  if (ids.isEmpty()) return "failed: no face ids given"
  if (ids.size > MAX_FACES_PER_MOVE) {
    return "failed: at most $MAX_FACES_PER_MOVE faces per move (got ${ids.size})"
  }
  val db = writableDatabase
  var newId = -1L
  db.beginTransaction()
  try {
    val lookup = readFaceLocations(db, ids)
    val missing = lookup.missingId
    if (missing != null) return "failed: no face with id $missing"
    val embeddings = ids.map { lookup.locations.getValue(it).embedding }
    val centroid = FaceClusterer.centroidOf(embeddings)
    val now = System.currentTimeMillis()
    val values =
      ContentValues().apply {
        put("name", "")
        put("locked", 0)
        put("hidden", 0)
        put("centroid", RagStore.floatsToBytes(centroid))
        put("dim", centroid.size)
        put("created_ms", now)
        put("updated_ms", now)
      }
    newId = db.insert(FaceStore.COLLECTIONS, null, values)
    if (newId <= 0) return "failed: could not create a new collection"
    val sources = LinkedHashSet<Long>()
    val move = ContentValues().apply { put("collection_id", newId) }
    for (id in ids) {
      val location = lookup.locations.getValue(id)
      db.update(FaceStore.FACES, move, "id = ?", arrayOf(id))
      sources.add(location.collectionId)
    }
    recomputeMovedCollections(db, sources, newId)
    db.setTransactionSuccessful()
  } finally {
    db.endTransaction()
  }
  return "succeeded: moved ${ids.size} face(s) to new collection $newId"
}
