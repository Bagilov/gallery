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

package com.google.ai.edge.gallery.services.textrag

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A text-like photo candidate detected in the media RAG index. */
data class MediaCandidateRow(
  val mediaId: String,
  val score: Double,
  val prompt: String,
  val status: String,
  val detectedAt: Long,
)

/**
 * SQLite store for the text/notes/scans RAG index (`text_rag.db`): one row per document plus one
 * row per embedded chunk (float32 little-endian blob, 768 dims for EmbeddingGemma). A linear cosine
 * scan over chunks is fast for phone-sized document collections.
 */
class TextRagStore(context: Context) :
  SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

  override fun onCreate(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE $DOCS (
        id TEXT PRIMARY KEY,
        uri TEXT NOT NULL,
        kind TEXT NOT NULL,
        title TEXT NOT NULL,
        source TEXT NOT NULL DEFAULT '',
        date_ms INTEGER NOT NULL,
        text TEXT NOT NULL DEFAULT '',
        tags TEXT NOT NULL DEFAULT '',
        content_hash TEXT NOT NULL DEFAULT '',
        size_bytes INTEGER NOT NULL DEFAULT 0,
        page_count INTEGER NOT NULL DEFAULT 0,
        chunk_count INTEGER NOT NULL DEFAULT 0,
        updated_ms INTEGER NOT NULL
      )
      """.trimIndent()
    )
    db.execSQL(
      """
      CREATE TABLE $CHUNKS (
        id TEXT PRIMARY KEY,
        doc_id TEXT NOT NULL,
        chunk_index INTEGER NOT NULL,
        text TEXT NOT NULL,
        embedding BLOB NOT NULL,
        dim INTEGER NOT NULL
      )
      """.trimIndent()
    )
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_text_chunks_doc ON $CHUNKS(doc_id)")
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_text_docs_hash ON $DOCS(content_hash)")
    createCandidatesTable(db)
  }

  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    if (oldVersion < 2) createCandidatesTable(db)
  }

  private fun createCandidatesTable(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS $CANDIDATES (
        media_id TEXT PRIMARY KEY,
        score REAL NOT NULL,
        prompt TEXT NOT NULL DEFAULT '',
        status TEXT NOT NULL DEFAULT 'candidate',
        detected_at INTEGER NOT NULL
      )
      """.trimIndent()
    )
  }

  fun upsertDoc(doc: TextDoc) {
    val values =
      ContentValues().apply {
        put("id", doc.id)
        put("uri", doc.uri)
        put("kind", doc.kind)
        put("title", doc.title)
        put("source", doc.source)
        put("date_ms", doc.dateMs)
        put("text", doc.text)
        put("tags", doc.tags.joinToString(","))
        put("content_hash", doc.contentHash)
        put("size_bytes", doc.sizeBytes)
        put("page_count", doc.pageCount)
        put("chunk_count", doc.chunkCount)
        put("updated_ms", doc.updatedMs)
      }
    writableDatabase.insertWithOnConflict(DOCS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
  }

  /** Replaces all chunks of [docId] in one transaction. */
  fun replaceChunks(docId: String, chunks: List<TextChunk>) {
    val db = writableDatabase
    db.beginTransaction()
    try {
      db.delete(CHUNKS, "doc_id = ?", arrayOf(docId))
      for (chunk in chunks) {
        val values =
          ContentValues().apply {
            put("id", chunk.id)
            put("doc_id", chunk.docId)
            put("chunk_index", chunk.index)
            put("text", chunk.text)
            put("embedding", floatsToBytes(chunk.embedding))
            put("dim", chunk.embedding.size)
          }
        db.insertWithOnConflict(CHUNKS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
  }

  fun getDoc(id: String): TextDoc? =
    readableDatabase
      .query(DOCS, null, "id = ?", arrayOf(id), null, null, null)
      .use { c -> if (c.moveToFirst()) c.toDoc() else null }

  fun allDocs(): List<TextDoc> =
    readableDatabase.query(DOCS, null, null, null, null, null, "date_ms DESC").use { c ->
      val out = ArrayList<TextDoc>()
      while (c.moveToNext()) out.add(c.toDoc())
      out
    }

  fun allChunks(): List<TextChunk> =
    readableDatabase.query(CHUNKS, null, null, null, null, null, null).use { c ->
      val out = ArrayList<TextChunk>()
      while (c.moveToNext()) out.add(c.toChunk())
      out
    }

  fun countDocs(): Int =
    readableDatabase.rawQuery("SELECT COUNT(*) FROM $DOCS", null).use { c ->
      if (c.moveToFirst()) c.getInt(0) else 0
    }

  fun countChunks(): Int =
    readableDatabase.rawQuery("SELECT COUNT(*) FROM $CHUNKS", null).use { c ->
      if (c.moveToFirst()) c.getInt(0) else 0
    }

  fun deleteDoc(id: String): Boolean {
    val db = writableDatabase
    db.beginTransaction()
    try {
      db.delete(CHUNKS, "doc_id = ?", arrayOf(id))
      val removed = db.delete(DOCS, "id = ?", arrayOf(id)) > 0
      db.setTransactionSuccessful()
      return removed
    } finally {
      db.endTransaction()
    }
  }

  fun updateTags(id: String, tags: List<String>, updatedMs: Long): Boolean {
    val values =
      ContentValues().apply {
        put("tags", tags.joinToString(","))
        put("updated_ms", updatedMs)
      }
    return writableDatabase.update(DOCS, values, "id = ?", arrayOf(id)) > 0
  }

  fun updateIndexState(id: String, chunkCount: Int, pageCount: Int, updatedMs: Long): Boolean {
    val values =
      ContentValues().apply {
        put("chunk_count", chunkCount)
        put("page_count", pageCount)
        put("updated_ms", updatedMs)
      }
    return writableDatabase.update(DOCS, values, "id = ?", arrayOf(id)) > 0
  }

  fun upsertCandidate(row: MediaCandidateRow) {
    val values =
      ContentValues().apply {
        put("media_id", row.mediaId)
        put("score", row.score)
        put("prompt", row.prompt)
        put("status", row.status)
        put("detected_at", row.detectedAt)
      }
    writableDatabase.insertWithOnConflict(CANDIDATES, null, values, SQLiteDatabase.CONFLICT_REPLACE)
  }

  fun allCandidates(): List<MediaCandidateRow> =
    readableDatabase.query(CANDIDATES, null, null, null, null, null, "score DESC").use { c ->
      val out = ArrayList<MediaCandidateRow>()
      while (c.moveToNext()) {
        out.add(
          MediaCandidateRow(
            mediaId = c.getString(c.getColumnIndexOrThrow("media_id")),
            score = c.getDouble(c.getColumnIndexOrThrow("score")),
            prompt = c.getString(c.getColumnIndexOrThrow("prompt")),
            status = c.getString(c.getColumnIndexOrThrow("status")),
            detectedAt = c.getLong(c.getColumnIndexOrThrow("detected_at")),
          )
        )
      }
      out
    }

  fun deleteCandidate(mediaId: String) {
    writableDatabase.delete(CANDIDATES, "media_id = ?", arrayOf(mediaId))
  }

  fun updateCandidateStatus(mediaId: String, status: String) {
    val values = ContentValues().apply { put("status", status) }
    writableDatabase.update(CANDIDATES, values, "media_id = ?", arrayOf(mediaId))
  }

  private fun Cursor.toDoc(): TextDoc =
    TextDoc(
      id = getString(getColumnIndexOrThrow("id")),
      uri = getString(getColumnIndexOrThrow("uri")),
      kind = getString(getColumnIndexOrThrow("kind")),
      title = getString(getColumnIndexOrThrow("title")),
      source = getString(getColumnIndexOrThrow("source")),
      dateMs = getLong(getColumnIndexOrThrow("date_ms")),
      text = getString(getColumnIndexOrThrow("text")),
      tags =
        getString(getColumnIndexOrThrow("tags"))
          .split(',')
          .map { it.trim() }
          .filter { it.isNotEmpty() },
      contentHash = getString(getColumnIndexOrThrow("content_hash")),
      sizeBytes = getLong(getColumnIndexOrThrow("size_bytes")),
      pageCount = getInt(getColumnIndexOrThrow("page_count")),
      chunkCount = getInt(getColumnIndexOrThrow("chunk_count")),
      updatedMs = getLong(getColumnIndexOrThrow("updated_ms")),
    )

  private fun Cursor.toChunk(): TextChunk =
    TextChunk(
      id = getString(getColumnIndexOrThrow("id")),
      docId = getString(getColumnIndexOrThrow("doc_id")),
      index = getInt(getColumnIndexOrThrow("chunk_index")),
      text = getString(getColumnIndexOrThrow("text")),
      embedding = bytesToFloats(getBlob(getColumnIndexOrThrow("embedding"))),
    )

  companion object {
    private const val DB_NAME = "text_rag.db"
    private const val DB_VERSION = 2
    private const val DOCS = "docs"
    private const val CHUNKS = "chunks"
    private const val CANDIDATES = "media_text_candidates"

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
