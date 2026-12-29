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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Agent-facing operations over the people index (used by the `face_*` intents). */
object FaceService {
  private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

  fun indexStatus(): String = FaceIndexJob.status()

  /** Lists visible (or all, when [includeHidden]) people collections with counts. */
  fun collections(context: Context, includeHidden: Boolean = false): String {
    val store = FaceStore(context)
    val list = store.collections(includeHidden)
    if (list.isEmpty()) return "no people collections yet (call face_index first)"
    val lines =
      list.joinToString("\n") { c ->
        val name = FaceDefaults.displayName(c).replace("\"", "'")
        "  - id=${c.id} name=\"$name\" faces=${c.count} " +
          "hidden=${c.hidden} locked=${c.locked} cover_media=${c.cover?.mediaId.orEmpty()}"
      }
    return "succeeded (people=${list.size})\n$lines"
  }

  /** Details of one person: id, name, face count and recent photos with face boxes. */
  fun collection(context: Context, id: Long, limit: Int = 200): String {
    if (id <= 0) return "failed: collection id is required (use face_collections)"
    val store = FaceStore(context)
    val collection = store.collection(id) ?: return "failed: no people collection with id $id"
    val faces = store.facesForCollection(id, limit)
    val name = FaceDefaults.displayName(collection).replace("\"", "'")
    val lines =
      faces.joinToString("\n") { f ->
        val date = dateFormat.format(Date(f.dateMs))
        "  - face=${f.id} media=${f.mediaId} \"${f.title}\" $date uri=${f.uri} " +
          "score=${String.format(Locale.US, "%.2f", f.detScore)}"
      }
    return "succeeded: id=${collection.id} name=\"$name\" faces=${collection.count} " +
      "hidden=${collection.hidden} locked=${collection.locked}\n$lines"
  }

  fun rename(context: Context, id: Long, name: String): String {
    if (id <= 0) return "failed: collection id is required (use face_collections)"
    val clean = name.trim()
    if (clean.isEmpty()) return "failed: name is required"
    val store = FaceStore(context)
    val existing = store.collection(id) ?: return "failed: no people collection with id $id"
    store.rename(id, clean)
    return "succeeded: collection $id (${existing.count} faces) renamed to \"$clean\""
  }

  fun merge(context: Context, source: Long, target: Long): String {
    if (source <= 0 || target <= 0) return "failed: source and target ids are required"
    return FaceStore(context).merge(source, target)
  }

  /**
   * Moves individual faces to another person ([targetId] > 0) or to a new person (targetId = 0).
   * Source and target centroids are recomputed; an emptied source person is removed.
   */
  fun move(context: Context, faceIds: List<String>, targetId: Long = 0L): String {
    if (faceIds.isEmpty()) {
      return "failed: faces list is required (use face_collection to get face ids)"
    }
    val store = FaceStore(context)
    return if (targetId > 0) store.moveFaces(faceIds, targetId) else store.moveFacesToNew(faceIds)
  }

  fun hide(context: Context, id: Long, hidden: Boolean): String {
    if (id <= 0) return "failed: collection id is required (use face_collections)"
    val store = FaceStore(context)
    val existing = store.collection(id) ?: return "failed: no people collection with id $id"
    store.setHidden(id, hidden)
    val verb = if (hidden) "hidden" else "shown"
    return "succeeded: collection $id (${existing.count} faces) $verb"
  }
}
