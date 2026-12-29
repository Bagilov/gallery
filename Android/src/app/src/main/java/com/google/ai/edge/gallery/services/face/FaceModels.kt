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

/** Face bounding box normalized to the image size (0..1). */
data class FaceBox(
  val x1: Float,
  val y1: Float,
  val x2: Float,
  val y2: Float,
) {
  val width: Float
    get() = (x2 - x1).coerceAtLeast(0f)

  val height: Float
    get() = (y2 - y1).coerceAtLeast(0f)
}

/** Raw detector output in pixels of the detection image. */
data class FaceDetection(
  val box: FaceBox,
  val detScore: Float,
  val kps: FloatArray,
)

/** A detected face after alignment and embedding, box normalized to the source image. */
data class FaceEmbedding(
  val box: FaceBox,
  val detScore: Float,
  val embedding: FloatArray,
)

/** One stored face joined with its media metadata (no embedding). */
data class FaceRow(
  val id: String,
  val mediaId: String,
  val uri: String,
  val title: String,
  val dateMs: Long,
  val bucket: String,
  val box: FaceBox,
  val detScore: Float,
  val collectionId: Long,
)

/** A cluster of faces that belong to one person. */
data class PersonCollection(
  val id: Long,
  val name: String,
  val count: Int,
  val locked: Boolean,
  val hidden: Boolean,
  val cover: FaceRow? = null,
)

/** A collection together with its centroid, used by online clustering. */
data class CollectionState(
  val id: Long,
  val centroid: FloatArray,
  val count: Int,
  val name: String = "",
  val locked: Boolean = false,
  val hidden: Boolean = false,
)

/** Person metadata exported in a gallery backup. */
data class FaceBackupPerson(
  val name: String,
  val locked: Boolean,
  val hidden: Boolean,
  val centroid: FloatArray,
)

/** A restored person name waiting for a matching cluster to be built during indexing. */
data class PendingPerson(
  val key: String,
  val name: String,
  val locked: Boolean,
  val hidden: Boolean,
  val centroid: FloatArray,
)

/** Optional filter for the face indexing job. */
data class FaceFilter(
  val force: Boolean = false,
  val folder: String = "",
  val dateFromMs: Long = 0L,
  val dateToMs: Long = 0L,
)

object FaceDefaults {
  const val DET_MODEL_ASSET = "models/faces/det_500m.onnx"
  const val REC_MODEL_ASSET = "models/faces/w600k_mbf.onnx"
  const val DET_SIZE = 1280
  const val DET_THRESHOLD = 0.5f
  const val NMS_THRESHOLD = 0.4f
  const val MAX_SIDE = 3000
  const val MIN_FACE_PX = 12
  const val EMBEDDING_DIM = 512

  /** Cosine similarity above which two faces are the same person (validated in experiment). */
  const val CLUSTER_THRESHOLD = 0.40f

  /** Minimum centroid similarity to restore a backed-up person onto an existing cluster. */
  const val BACKUP_MATCH_THRESHOLD = 0.35f

  fun displayName(collection: PersonCollection): String =
    collection.name.ifBlank { "Человек ${collection.id}" }
}
