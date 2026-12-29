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

/**
 * Pure matching used when restoring people metadata from a gallery backup. Backup entries carry
 * centroid embeddings (not face ids), so they are matched to current clusters one-to-one by cosine
 * similarity above [FaceDefaults.BACKUP_MATCH_THRESHOLD].
 */
object FaceBackupMatcher {

  data class Match(val backupIndex: Int, val collectionId: Long, val score: Float)

  /** Greedy one-to-one matching by descending similarity. */
  fun match(
    backups: List<FaceBackupPerson>,
    currents: List<CollectionState>,
    threshold: Float = FaceDefaults.BACKUP_MATCH_THRESHOLD,
  ): List<Match> {
    val candidates = ArrayList<Match>()
    for ((bi, backup) in backups.withIndex()) {
      if (backup.centroid.isEmpty()) continue
      for (current in currents) {
        if (current.centroid.isEmpty()) continue
        val score = FaceClusterer.cosine(backup.centroid, current.centroid)
        if (score >= threshold) candidates.add(Match(bi, current.id, score))
      }
    }
    candidates.sortWith(compareByDescending<Match> { it.score }.thenBy { it.backupIndex })
    val usedBackups = HashSet<Int>()
    val usedCollections = HashSet<Long>()
    val out = ArrayList<Match>()
    for (candidate in candidates) {
      if (candidate.backupIndex in usedBackups) continue
      if (candidate.collectionId in usedCollections) continue
      usedBackups.add(candidate.backupIndex)
      usedCollections.add(candidate.collectionId)
      out.add(candidate)
    }
    return out
  }

  /** Stable key for a pending restored person row: hash of the quantized centroid. */
  fun pendingKey(person: FaceBackupPerson): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    val buffer = java.nio.ByteBuffer.allocate(person.centroid.size * 4)
    for (value in person.centroid) buffer.putFloat(Math.round(value * 10000f) / 10000f)
    digest.update(buffer.array())
    digest.update(person.name.toByteArray())
    return digest.digest().joinToString("") { "%02x".format(it) }.take(32)
  }
}
