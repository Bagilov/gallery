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

/** Merges [source] into [target] (faces move, centroid is the weighted mean). */
fun FaceStore.merge(source: Long, target: Long): String {
  if (source == target) return "failed: source and target collections are the same"
  val states = collectionStates().associateBy { it.id }
  val src = states[source] ?: return "failed: no collection with id $source"
  val dst = states[target] ?: return "failed: no collection with id $target"
  val merged = FaceClusterer.mergeCentroids(src, dst)
  val db = writableDatabase
  db.beginTransaction()
  try {
    val move = ContentValues().apply { put("collection_id", target) }
    db.update(FaceStore.FACES, move, "collection_id = ?", arrayOf(source.toString()))
    val values =
      ContentValues().apply {
        put("centroid", RagStore.floatsToBytes(merged))
        put("dim", merged.size)
        if (dst.name.isBlank() && src.name.isNotBlank()) put("name", src.name)
        put("locked", if (dst.locked || src.locked) 1 else 0)
        put("updated_ms", System.currentTimeMillis())
      }
    db.update(FaceStore.COLLECTIONS, values, "id = ?", arrayOf(target.toString()))
    db.delete(FaceStore.COLLECTIONS, "id = ?", arrayOf(source.toString()))
    db.setTransactionSuccessful()
  } finally {
    db.endTransaction()
  }
  return "succeeded: merged collection $source into $target (faces=${src.count + dst.count})"
}


/** Applies restored person metadata to an existing collection. */
fun FaceStore.updateMeta(id: Long, name: String?, locked: Boolean, hidden: Boolean) {
  val state = collectionStates().firstOrNull { it.id == id } ?: return
  val values =
    ContentValues().apply {
      put("name", name?.trim()?.take(100) ?: state.name)
      put("locked", if (locked) 1 else 0)
      put("hidden", if (hidden) 1 else 0)
      put("updated_ms", System.currentTimeMillis())
    }
  writableDatabase.update(FaceStore.COLLECTIONS, values, "id = ?", arrayOf(id.toString()))
}

/** Named or non-default collections to include in a metadata backup. */
fun FaceStore.backupPeople(): List<FaceBackupPerson> =
  collectionStates(includeEmpty = false)
    .filter { it.name.isNotBlank() || it.locked || it.hidden }
    .map { FaceBackupPerson(it.name, it.locked, it.hidden, it.centroid) }

fun FaceStore.addPending(person: FaceBackupPerson, key: String) {
  val values =
    ContentValues().apply {
      put("map_key", key)
      put("name", person.name.trim().take(100))
      put("locked", if (person.locked) 1 else 0)
      put("hidden", if (person.hidden) 1 else 0)
      put("centroid", RagStore.floatsToBytes(person.centroid))
      put("dim", person.centroid.size)
      put("restored_ms", System.currentTimeMillis())
    }
  writableDatabase.insertWithOnConflict(FaceStore.PENDING, null, values, SQLiteDatabase.CONFLICT_REPLACE)
}

fun FaceStore.pendingPeople(): List<PendingPerson> =
  readableDatabase.query(FaceStore.PENDING, null, null, null, null, null, "restored_ms ASC").use { c ->
    val out = ArrayList<PendingPerson>()
    while (c.moveToNext()) {
      val emb = RagStore.bytesToFloats(c.getBlob(c.getColumnIndexOrThrow("centroid")))
      if (emb.isEmpty()) continue
      out.add(
        PendingPerson(
          key = c.getString(c.getColumnIndexOrThrow("map_key")),
          name = c.getString(c.getColumnIndexOrThrow("name")),
          locked = c.getInt(c.getColumnIndexOrThrow("locked")) != 0,
          hidden = c.getInt(c.getColumnIndexOrThrow("hidden")) != 0,
          centroid = emb,
        )
      )
    }
    out
  }

fun FaceStore.deletePending(key: String) {
  writableDatabase.delete(FaceStore.PENDING, "map_key = ?", arrayOf(key))
}

