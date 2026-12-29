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

fun FaceStore.insertFace(
  mediaId: String,
  faceIndex: Int,
  embedding: FaceEmbedding,
  collectionId: Long,
): String {
  val id = "$mediaId#$faceIndex"
  val values =
    ContentValues().apply {
      put("id", id)
      put("media_id", mediaId)
      put("face_index", faceIndex)
      put("x1", embedding.box.x1)
      put("y1", embedding.box.y1)
      put("x2", embedding.box.x2)
      put("y2", embedding.box.y2)
      put("det_score", embedding.detScore)
      put("embedding", RagStore.floatsToBytes(embedding.embedding))
      put("dim", embedding.embedding.size)
      put("collection_id", collectionId)
      put("created_ms", System.currentTimeMillis())
    }
  writableDatabase.insertWithOnConflict(FaceStore.FACES, null, values, SQLiteDatabase.CONFLICT_REPLACE)
  return id
}


fun FaceStore.recordMedia(
  mediaId: String,
  uri: String,
  title: String,
  dateMs: Long,
  bucket: String,
  sizeBytes: Long,
  facesCount: Int,
  error: String = "",
) {
  val values =
    ContentValues().apply {
      put("media_id", mediaId)
      put("uri", uri)
      put("title", title)
      put("date_ms", dateMs)
      put("bucket", bucket)
      put("size_bytes", sizeBytes)
      put("faces_count", facesCount)
      put("error", error)
      put("processed_ms", System.currentTimeMillis())
    }
  writableDatabase.insertWithOnConflict(FaceStore.MEDIA, null, values, SQLiteDatabase.CONFLICT_REPLACE)
}

