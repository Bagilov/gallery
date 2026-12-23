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

package com.google.ai.edge.gallery.services.rag

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One indexed media item (photo or video frame) with its embedding and tags. */
data class RagItem(
  val id: String,
  val uri: String,
  val kind: String,
  val title: String,
  val dateMs: Long,
  val description: String,
  val tags: List<String>,
  val embedding: FloatArray,
  val updatedMs: Long,
  val contentHash: String = "",
  val sizeBytes: Long = 0,
  val width: Int = 0,
  val height: Int = 0,
  val bucket: String = "",
)

/**
 * SQLite store for the media RAG index: one row per photo/video with its embedding vector
 * (float32 little-endian blob), metadata and tags. Embeddings are small (768 dims ≈ 3 KB), so a
 * linear cosine scan in [MediaRagService] is fast for phone-sized libraries.
 */
class RagStore(context: Context) :
  SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

  override fun onCreate(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE $TABLE (
        id TEXT PRIMARY KEY,
        uri TEXT NOT NULL,
        kind TEXT NOT NULL,
        title TEXT NOT NULL,
        date_ms INTEGER NOT NULL,
        description TEXT NOT NULL DEFAULT '',
        tags TEXT NOT NULL DEFAULT '',
        embedding BLOB NOT NULL,
        dim INTEGER NOT NULL,
        updated_ms INTEGER NOT NULL,
        content_hash TEXT NOT NULL DEFAULT '',
        size_bytes INTEGER NOT NULL DEFAULT 0,
        width INTEGER NOT NULL DEFAULT 0,
        height INTEGER NOT NULL DEFAULT 0,
        bucket TEXT NOT NULL DEFAULT ''
      )
      """.trimIndent()
    )
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_hash ON $TABLE(content_hash)")
  }

  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    if (oldVersion < 2) {
      db.execSQL("ALTER TABLE $TABLE ADD COLUMN content_hash TEXT NOT NULL DEFAULT ''")
      db.execSQL("ALTER TABLE $TABLE ADD COLUMN size_bytes INTEGER NOT NULL DEFAULT 0")
      db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_hash ON $TABLE(content_hash)")
    }
    if (oldVersion < 3) {
      db.execSQL("ALTER TABLE $TABLE ADD COLUMN width INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE $TABLE ADD COLUMN height INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE $TABLE ADD COLUMN bucket TEXT NOT NULL DEFAULT ''")
    }
  }

  fun upsert(item: RagItem) {
    val values =
      ContentValues().apply {
        put("id", item.id)
        put("uri", item.uri)
        put("kind", item.kind)
        put("title", item.title)
        put("date_ms", item.dateMs)
        put("description", item.description)
        put("tags", item.tags.joinToString(","))
        put("embedding", floatsToBytes(item.embedding))
        put("dim", item.embedding.size)
        put("updated_ms", item.updatedMs)
        put("content_hash", item.contentHash)
        put("size_bytes", item.sizeBytes)
        put("width", item.width)
        put("height", item.height)
        put("bucket", item.bucket)
      }
    writableDatabase.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
  }

  fun get(id: String): RagItem? =
    readableDatabase
      .query(TABLE, null, "id = ?", arrayOf(id), null, null, null)
      .use { c -> if (c.moveToFirst()) c.toItem() else null }

  fun all(): List<RagItem> =
    readableDatabase.query(TABLE, null, null, null, null, null, "date_ms DESC").use { c ->
      val out = ArrayList<RagItem>()
      while (c.moveToNext()) out.add(c.toItem())
      out
    }

  fun count(): Int =
    readableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE", null).use { c ->
      if (c.moveToFirst()) c.getInt(0) else 0
    }

  /** Removes entries by id (after the media was trashed/deleted from MediaStore). */
  fun delete(ids: Collection<String>): Int {
    if (ids.isEmpty()) return 0
    var removed = 0
    val db = writableDatabase
    for (id in ids) removed += db.delete(TABLE, "id = ?", arrayOf(id))
    return removed
  }

  /** Backfills content hash/size for rows indexed before dedup existed. */
  fun updateHash(id: String, contentHash: String, sizeBytes: Long): Boolean {
    val values =
      ContentValues().apply {
        put("content_hash", contentHash)
        put("size_bytes", sizeBytes)
      }
    return writableDatabase.update(TABLE, values, "id = ?", arrayOf(id)) > 0
  }

  fun updateTags(id: String, tags: List<String>, updatedMs: Long): Boolean {
    val values =
      ContentValues().apply {
        put("tags", tags.joinToString(","))
        put("updated_ms", updatedMs)
      }
    return writableDatabase.update(TABLE, values, "id = ?", arrayOf(id)) > 0
  }

  fun updateDescriptionAndTags(
    id: String,
    description: String,
    tags: List<String>,
    updatedMs: Long,
  ): Boolean {
    val values =
      ContentValues().apply {
        put("description", description)
        put("tags", tags.joinToString(","))
        put("updated_ms", updatedMs)
      }
    return writableDatabase.update(TABLE, values, "id = ?", arrayOf(id)) > 0
  }

  private fun Cursor.toItem(): RagItem {
    val blob = getBlob(getColumnIndexOrThrow("embedding"))
    return RagItem(
      id = getString(getColumnIndexOrThrow("id")),
      uri = getString(getColumnIndexOrThrow("uri")),
      kind = getString(getColumnIndexOrThrow("kind")),
      title = getString(getColumnIndexOrThrow("title")),
      dateMs = getLong(getColumnIndexOrThrow("date_ms")),
      description = getString(getColumnIndexOrThrow("description")),
      tags =
        getString(getColumnIndexOrThrow("tags"))
          .split(',')
          .map { it.trim() }
          .filter { it.isNotEmpty() },
      embedding = bytesToFloats(blob),
      updatedMs = getLong(getColumnIndexOrThrow("updated_ms")),
      contentHash =
        getColumnIndex("content_hash").let { if (it >= 0) getString(it).orEmpty() else "" },
      sizeBytes = getColumnIndex("size_bytes").let { if (it >= 0) getLong(it) else 0L },
      width = getColumnIndex("width").let { if (it >= 0) getInt(it) else 0 },
      height = getColumnIndex("height").let { if (it >= 0) getInt(it) else 0 },
      bucket = getColumnIndex("bucket").let { if (it >= 0) getString(it).orEmpty() else "" },
    )
  }

  companion object {
    private const val DB_NAME = "media_rag.db"
    private const val DB_VERSION = 3
    private const val TABLE = "media"

    internal fun floatsToBytes(values: FloatArray): ByteArray {
      val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
      for (v in values) buffer.putFloat(v)
      return buffer.array()
    }

    internal fun bytesToFloats(bytes: ByteArray): FloatArray {
      val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
      val out = FloatArray(bytes.size / 4)
      for (i in out.indices) out[i] = buffer.float
      return out
    }
  }
}
