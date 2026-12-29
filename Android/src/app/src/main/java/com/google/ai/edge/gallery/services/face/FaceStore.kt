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
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.google.ai.edge.gallery.services.rag.RagStore

/**
 * SQLite store for the on-device people index (`face_rag.db`): processed media, faces with
 * 512-d ArcFace embeddings, person collections with centroids and pending restored names.
 */
class FaceStore(context: Context, databaseName: String = DB_NAME) :
  SQLiteOpenHelper(context.applicationContext, databaseName, null, DB_VERSION) {

  override fun onCreate(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE $MEDIA (
        media_id TEXT PRIMARY KEY,
        uri TEXT NOT NULL,
        title TEXT NOT NULL DEFAULT '',
        date_ms INTEGER NOT NULL DEFAULT 0,
        bucket TEXT NOT NULL DEFAULT '',
        size_bytes INTEGER NOT NULL DEFAULT 0,
        faces_count INTEGER NOT NULL DEFAULT 0,
        error TEXT NOT NULL DEFAULT '',
        processed_ms INTEGER NOT NULL DEFAULT 0
      )
      """.trimIndent()
    )
    db.execSQL(
      """
      CREATE TABLE $FACES (
        id TEXT PRIMARY KEY,
        media_id TEXT NOT NULL,
        face_index INTEGER NOT NULL,
        x1 REAL NOT NULL,
        y1 REAL NOT NULL,
        x2 REAL NOT NULL,
        y2 REAL NOT NULL,
        det_score REAL NOT NULL,
        embedding BLOB NOT NULL,
        dim INTEGER NOT NULL,
        collection_id INTEGER NOT NULL,
        created_ms INTEGER NOT NULL
      )
      """.trimIndent()
    )
    db.execSQL(
      """
      CREATE TABLE $COLLECTIONS (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        name TEXT NOT NULL DEFAULT '',
        locked INTEGER NOT NULL DEFAULT 0,
        hidden INTEGER NOT NULL DEFAULT 0,
        centroid BLOB NOT NULL,
        dim INTEGER NOT NULL,
        created_ms INTEGER NOT NULL,
        updated_ms INTEGER NOT NULL
      )
      """.trimIndent()
    )
    db.execSQL(
      """
      CREATE TABLE $PENDING (
        map_key TEXT PRIMARY KEY,
        name TEXT NOT NULL DEFAULT '',
        locked INTEGER NOT NULL DEFAULT 0,
        hidden INTEGER NOT NULL DEFAULT 0,
        centroid BLOB NOT NULL,
        dim INTEGER NOT NULL,
        restored_ms INTEGER NOT NULL
      )
      """.trimIndent()
    )
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_faces_media ON $FACES(media_id)")
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_faces_collection ON $FACES(collection_id)")
  }

  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

  /** Media ids indexed at a given DATE_MODIFIED, used to skip unchanged photos. */
  fun mediaDates(): Map<String, Long> =
    readableDatabase.query(MEDIA, arrayOf("media_id", "date_ms"), null, null, null, null, null).use {
      c ->
      val out = HashMap<String, Long>()
      while (c.moveToNext()) out[c.getString(0)] = c.getLong(1)
      out
    }

  /** Removes all old faces of [mediaId] (before re-indexing) and returns affected collections. */
  fun deleteFacesOfMedia(mediaId: String): List<Long> {
    val affected = mutableListOf<Long>()
    readableDatabase
      .query(
        FACES,
        arrayOf("collection_id"),
        "media_id = ?",
        arrayOf(mediaId),
        "collection_id",
        null,
        null,
      )
      .use { c -> while (c.moveToNext()) affected.add(c.getLong(0)) }
    if (affected.isNotEmpty()) {
      writableDatabase.delete(FACES, "media_id = ?", arrayOf(mediaId))
    }
    return affected
  }

  /** Collections with at least one face, largest first; hidden ones only when requested. */
  fun collections(includeHidden: Boolean = false): List<PersonCollection> {
    val sql =
      "SELECT c.id, c.name, c.locked, c.hidden, COUNT(f.id) AS cnt " +
        "FROM $COLLECTIONS c JOIN $FACES f ON f.collection_id = c.id " +
        (if (includeHidden) "" else "WHERE c.hidden = 0 ") +
        "GROUP BY c.id ORDER BY cnt DESC, c.id ASC"
    val rows = ArrayList<PersonCollection>()
    readableDatabase.rawQuery(sql, null).use { c ->
      while (c.moveToNext()) {
        val id = c.getLong(0)
        rows.add(
          PersonCollection(
            id = id,
            name = c.getString(1),
            locked = c.getInt(2) != 0,
            hidden = c.getInt(3) != 0,
            count = c.getInt(4),
            cover = facesForCollection(id, 1).firstOrNull(),
          )
        )
      }
    }
    return rows
  }

  /** Faces of one collection, newest photos first. */
  fun facesForCollection(collectionId: Long, limit: Int = 200): List<FaceRow> =
    readableDatabase
      .rawQuery(
        "SELECT f.id, f.media_id, m.uri, m.title, m.date_ms, m.bucket, f.x1, f.y1, f.x2, f.y2, " +
          "f.det_score FROM $FACES f JOIN $MEDIA m ON m.media_id = f.media_id " +
          "WHERE f.collection_id = ? ORDER BY m.date_ms DESC, f.det_score DESC LIMIT ?",
        arrayOf(collectionId.toString(), limit.coerceIn(1, 5000).toString()),
      )
      .use { c ->
        val out = ArrayList<FaceRow>()
        while (c.moveToNext()) {
          out.add(
            FaceRow(
              id = c.getString(0),
              mediaId = c.getString(1),
              uri = c.getString(2),
              title = c.getString(3),
              dateMs = c.getLong(4),
              bucket = c.getString(5),
              box = FaceBox(c.getFloat(6), c.getFloat(7), c.getFloat(8), c.getFloat(9)),
              detScore = c.getFloat(10),
              collectionId = collectionId,
            )
          )
        }
        out
      }

  fun collection(id: Long): PersonCollection? =
    collections(includeHidden = true).firstOrNull { it.id == id }

  /** All collection centroids including empty rows, for backup restore matching. */
  fun collectionStates(includeEmpty: Boolean = true): List<CollectionState> {
    val sql =
      "SELECT c.id, c.centroid, c.dim, c.name, c.locked, c.hidden, " +
        "(SELECT COUNT(*) FROM $FACES f WHERE f.collection_id = c.id) AS cnt FROM $COLLECTIONS c " +
        (if (includeEmpty) "" else "WHERE (SELECT COUNT(*) FROM $FACES f WHERE f.collection_id = c.id) > 0 ") +
        "ORDER BY c.id ASC"
    return readableDatabase.rawQuery(sql, null).use { c ->
      val out = ArrayList<CollectionState>()
      while (c.moveToNext()) {
        val dim = c.getInt(2)
        val emb = RagStore.bytesToFloats(c.getBlob(1))
        if (dim > 0 && emb.isNotEmpty()) {
          out.add(
            CollectionState(
              id = c.getLong(0),
              centroid = emb,
              count = c.getInt(6),
              name = c.getString(3),
              locked = c.getInt(4) != 0,
              hidden = c.getInt(5) != 0,
            )
          )
        }
      }
      out
    }
  }

  fun createCollection(
    name: String,
    centroid: FloatArray,
    locked: Boolean = false,
    hidden: Boolean = false,
  ): Long {
    val now = System.currentTimeMillis()
    val values =
      ContentValues().apply {
        put("name", name.trim())
        put("locked", if (locked) 1 else 0)
        put("hidden", if (hidden) 1 else 0)
        put("centroid", RagStore.floatsToBytes(centroid))
        put("dim", centroid.size)
        put("created_ms", now)
        put("updated_ms", now)
      }
    return writableDatabase.insert(COLLECTIONS, null, values)
  }

  fun updateCentroid(id: Long, centroid: FloatArray) {
    val values =
      ContentValues().apply {
        put("centroid", RagStore.floatsToBytes(centroid))
        put("dim", centroid.size)
        put("updated_ms", System.currentTimeMillis())
      }
    writableDatabase.update(COLLECTIONS, values, "id = ?", arrayOf(id.toString()))
  }

  /**
   * Recomputes centroids of [ids] after faces were removed or remapped. Empty collections keep
   * their centroid when named or locked, and are deleted otherwise.
   */
  fun recomputeCollections(ids: Collection<Long>) {
    for (id in ids) {
      val embeddings = ArrayList<FloatArray>()
      readableDatabase
        .query(FACES, arrayOf("embedding"), "collection_id = ?", arrayOf(id.toString()), null, null, null)
        .use { c -> while (c.moveToNext()) embeddings.add(RagStore.bytesToFloats(c.getBlob(0))) }
      if (embeddings.isEmpty()) {
        val state = collectionStates().firstOrNull { it.id == id } ?: continue
        if (!state.locked && state.name.isBlank()) {
          writableDatabase.delete(COLLECTIONS, "id = ?", arrayOf(id.toString()))
        }
        continue
      }
      updateCentroid(id, FaceClusterer.centroidOf(embeddings))
    }
  }

  fun rename(id: Long, name: String): Boolean {
    val clean = name.trim()
    if (clean.isEmpty()) return false
    val values =
      ContentValues().apply {
        put("name", clean.take(100))
        put("updated_ms", System.currentTimeMillis())
      }
    return writableDatabase.update(COLLECTIONS, values, "id = ?", arrayOf(id.toString())) > 0
  }

  fun setHidden(id: Long, hidden: Boolean): Boolean {
    val values =
      ContentValues().apply {
        put("hidden", if (hidden) 1 else 0)
        put("updated_ms", System.currentTimeMillis())
      }
    return writableDatabase.update(COLLECTIONS, values, "id = ?", arrayOf(id.toString())) > 0
  }

  companion object {
    const val DB_NAME = "face_rag.db"
    const val DB_VERSION = 1
    const val MEDIA = "face_media"
    const val FACES = "faces"
    const val COLLECTIONS = "face_collections"
    const val PENDING = "face_pending_people"
  }
}

