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
    createPendingMetaTable(db)
  }

  private fun createPendingMetaTable(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS $PENDING_TABLE (
        map_key TEXT PRIMARY KEY,
        content_hash TEXT NOT NULL DEFAULT '',
        title TEXT NOT NULL DEFAULT '',
        size_bytes INTEGER NOT NULL DEFAULT 0,
        tags TEXT NOT NULL DEFAULT '',
        description TEXT NOT NULL DEFAULT '',
        updated_ms INTEGER NOT NULL DEFAULT 0
      )
      """
        .trimIndent()
    )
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
    if (oldVersion < 4) {
      createPendingMetaTable(db)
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

  /** All rows ordered by date without decoding embedding blobs. */
  fun allMetadata(): List<RagItem> =
    readableDatabase
      .query(TABLE, META_COLUMNS, null, null, null, null, "date_ms DESC")
      .use { c ->
        val out = ArrayList<RagItem>()
        while (c.moveToNext()) out.add(c.toItem())
        out
      }

  /** Metadata restored from a backup for an item that has not been indexed yet. */
  data class PendingMeta(
    val mapKey: String,
    val contentHash: String,
    val title: String,
    val sizeBytes: Long,
    val tags: List<String>,
    val description: String,
  )

  /** Stores backup metadata until the matching media item gets indexed. */
  fun upsertPendingMeta(
    contentHash: String,
    title: String,
    sizeBytes: Long,
    tags: List<String>,
    description: String,
    updatedMs: Long,
  ) {
    val values =
      ContentValues().apply {
        put("map_key", pendingKey(contentHash, title, sizeBytes))
        put("content_hash", contentHash)
        put("title", title)
        put("size_bytes", sizeBytes)
        put("tags", tags.joinToString(","))
        put("description", description)
        put("updated_ms", updatedMs)
      }
    writableDatabase.insertWithOnConflict(
      PENDING_TABLE,
      null,
      values,
      SQLiteDatabase.CONFLICT_REPLACE,
    )
  }

  /** Finds pending backup metadata by content hash first, then by file name (and size if known). */
  fun findPendingMeta(contentHash: String, title: String, sizeBytes: Long): PendingMeta? {
    if (contentHash.isNotEmpty()) {
      readableDatabase
        .query(
          PENDING_TABLE,
          null,
          "content_hash = ?",
          arrayOf(contentHash),
          null,
          null,
          "updated_ms DESC",
          "1",
        )
        .use { c -> if (c.moveToFirst()) return c.toPendingMeta() }
    }
    if (title.isBlank()) return null
    val selection = if (sizeBytes > 0) "lower(title) = ? AND size_bytes = ?" else "lower(title) = ?"
    val args =
      if (sizeBytes > 0) arrayOf(title.lowercase(), sizeBytes.toString())
      else arrayOf(title.lowercase())
    readableDatabase
      .query(PENDING_TABLE, null, selection, args, null, null, "updated_ms DESC", "1")
      .use { c -> if (c.moveToFirst()) return c.toPendingMeta() }
    return null
  }

  /** Removes a pending backup entry once its metadata has been applied to an indexed item. */
  fun deletePendingMeta(mapKey: String) {
    writableDatabase.delete(PENDING_TABLE, "map_key = ?", arrayOf(mapKey))
  }

  private fun Cursor.toPendingMeta(): PendingMeta =
    PendingMeta(
      mapKey = getString(getColumnIndexOrThrow("map_key")),
      contentHash = getString(getColumnIndexOrThrow("content_hash")),
      title = getString(getColumnIndexOrThrow("title")),
      sizeBytes = getLong(getColumnIndexOrThrow("size_bytes")),
      tags =
        getString(getColumnIndexOrThrow("tags"))
          .split(',')
          .map { it.trim() }
          .filter { it.isNotEmpty() },
      description = getString(getColumnIndexOrThrow("description")),
    )

  private fun pendingKey(contentHash: String, title: String, sizeBytes: Long): String =
    if (contentHash.isNotEmpty()) "h:$contentHash" else "t:${title.lowercase()}|$sizeBytes"

  /**
   * One metadata page (newest first) without decoding embedding blobs. When [tag] is non-blank,
   * only rows with that exact tag (case-insensitive) are returned.
   */
  fun metadataPage(limit: Int, offset: Int = 0, tag: String = ""): List<RagItem> {
    val safeLimit = limit.coerceAtLeast(1)
    val safeOffset = offset.coerceAtLeast(0)
    val cleanTag = tag.trim()
    if (cleanTag.isEmpty()) {
      return readableDatabase
        .query(
          TABLE,
          META_COLUMNS,
          null,
          null,
          null,
          null,
          "date_ms DESC",
          "$safeLimit OFFSET $safeOffset",
        )
        .use { c ->
          val out = ArrayList<RagItem>(safeLimit)
          while (c.moveToNext()) out.add(c.toItem())
          out
        }
    }
    return readableDatabase
      .query(
        TABLE,
        META_COLUMNS,
        "lower(tags) LIKE ?",
        arrayOf("%${cleanTag.lowercase()}%"),
        null,
        null,
        "date_ms DESC",
      )
      .use { c ->
        val out = ArrayList<RagItem>(safeLimit)
        val tagsIndex = c.getColumnIndexOrThrow("tags")
        var matched = 0
        while (c.moveToNext()) {
          val tags = c.getString(tagsIndex).split(',').map { it.trim() }
          if (tags.none { it.equals(cleanTag, ignoreCase = true) }) continue
          if (matched++ < safeOffset) continue
          out.add(c.toItem())
          if (out.size >= safeLimit) break
        }
        out
      }
  }

  /** All distinct non-empty tags across indexed media, without reading embedding blobs. */
  fun allTags(): List<String> =
    readableDatabase.rawQuery("SELECT tags FROM $TABLE", null).use { c ->
      val out = mutableSetOf<String>()
      while (c.moveToNext()) {
        for (tag in c.getString(0).split(',')) {
          val clean = tag.trim()
          if (clean.isNotEmpty()) out.add(clean)
        }
      }
      out.sorted()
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
    val embeddingIndex = getColumnIndex("embedding")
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
      embedding = if (embeddingIndex >= 0) bytesToFloats(getBlob(embeddingIndex)) else FloatArray(0),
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
    private const val DB_VERSION = 4
    private const val TABLE = "media"
    private const val PENDING_TABLE = "meta_pending"
    private val META_COLUMNS =
      arrayOf(
        "id",
        "uri",
        "kind",
        "title",
        "date_ms",
        "description",
        "tags",
        "updated_ms",
        "content_hash",
        "size_bytes",
        "width",
        "height",
        "bucket",
      )

    internal fun floatsToBytes(values: FloatArray): ByteArray {
      val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
      buffer.asFloatBuffer().put(values)
      return buffer.array()
    }

    internal fun bytesToFloats(bytes: ByteArray): FloatArray {
      val out = FloatArray(bytes.size / 4)
      ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
      return out
    }
  }
}
