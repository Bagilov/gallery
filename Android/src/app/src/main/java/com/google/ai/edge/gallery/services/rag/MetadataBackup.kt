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

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.ai.edge.gallery.services.face.FaceBackupMatcher
import com.google.ai.edge.gallery.services.face.FaceBackupPerson
import com.google.ai.edge.gallery.services.face.FaceDefaults
import com.google.ai.edge.gallery.services.face.FaceStore
import com.google.ai.edge.gallery.services.face.addPending
import com.google.ai.edge.gallery.services.face.backupPeople
import com.google.ai.edge.gallery.services.face.updateMeta
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Backup of non-recomputable media index metadata (tags, descriptions) together with the keys
 * needed to remap it after a reinstall or re-index: the content hash and the file name/size.
 * Embeddings are intentionally excluded — they are rebuilt by indexing.
 */
@Serializable
data class MetadataBackupEntry(
  val id: String = "",
  val contentHash: String = "",
  val title: String = "",
  val kind: String = "",
  val sizeBytes: Long = 0L,
  val tags: List<String> = emptyList(),
  val description: String = "",
  val updatedMs: Long = 0L,
)

/**
 * User-assigned people metadata: collection name, flags and its centroid embedding. Faces and
 * their embeddings are recomputable, so only centroids are backed up to rematch people after a
 * reinstall (either immediately or later, when photos get indexed again).
 */
@Serializable
data class FacePersonBackup(
  val name: String = "",
  val locked: Boolean = false,
  val hidden: Boolean = false,
  val centroid: List<Float> = emptyList(),
)

/** Serialized metadata backup file (JSON). */
@Serializable
data class MetadataBackupFile(
  val schema: Int = MetadataBackup.SCHEMA_VERSION,
  val createdAtMs: Long = 0L,
  val entries: List<MetadataBackupEntry> = emptyList(),
  val facePeople: List<FacePersonBackup> = emptyList(),
)

/** Outcome of restoring a metadata backup into the media index. */
data class MetadataRestoreResult(
  val matchedByHash: Int = 0,
  val matchedByTitle: Int = 0,
  val pending: Int = 0,
  val skipped: Int = 0,
  val totalEntries: Int = 0,
  val peopleMatched: Int = 0,
  val peoplePending: Int = 0,
) {
  val matched: Int
    get() = matchedByHash + matchedByTitle
}

object MetadataBackup {
  const val SCHEMA_VERSION = 2
  private const val TAG = "AGMetadataBackup"
  private const val PAGE_SIZE = 1000
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  /** Parses and validates backup JSON, rejecting unsupported schemas. */
  internal fun parseBackup(text: String): MetadataBackupFile {
    val payload = json.decodeFromString<MetadataBackupFile>(text)
    if (payload.schema !in 1..SCHEMA_VERSION) {
      throw IllegalArgumentException("unsupported backup schema ${payload.schema}")
    }
    return payload
  }

  /** Merges restored tags into existing ones, trimming and removing duplicates. */
  internal fun mergeTags(existing: List<String>, restored: List<String>): List<String> =
    (existing + restored).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

  /** Writes all indexed items that carry tags or a description into [uri] as JSON. */
  suspend fun exportTo(context: Context, uri: Uri): Int =
    withContext(Dispatchers.IO) {
      val entries = collectEntries(context)
      val people = collectPeople(context)
      val payload =
        MetadataBackupFile(
          createdAtMs = System.currentTimeMillis(),
          entries = entries,
          facePeople = people,
        )
      val text = json.encodeToString(payload)
      context.contentResolver.openOutputStream(uri, "wt")?.use {
        it.write(text.toByteArray(Charsets.UTF_8))
      } ?: throw IOException("cannot open backup file for writing")
      entries.size
    }

  /** Reads backup JSON from [uri] and remaps metadata onto the current index by hash or name. */
  suspend fun restoreFrom(context: Context, uri: Uri): MetadataRestoreResult =
    withContext(Dispatchers.IO) {
      val text =
        context.contentResolver.openInputStream(uri)?.use {
          it.readBytes().toString(Charsets.UTF_8)
        } ?: throw IOException("cannot open backup file for reading")
      restoreJson(context, text)
    }

  internal fun restoreJson(context: Context, text: String): MetadataRestoreResult {
    val payload = parseBackup(text)
    val store = RagStore(context)
    val byHash = HashMap<String, RagItem>()
    val byTitle = HashMap<String, MutableList<RagItem>>()
    for (item in store.allMetadata()) {
      if (item.contentHash.isNotEmpty()) byHash.putIfAbsent(item.contentHash, item)
      byTitle.getOrPut(item.title.lowercase()) { mutableListOf() }.add(item)
    }
    var matchedByHash = 0
    var matchedByTitle = 0
    var pending = 0
    var skipped = 0
    val now = System.currentTimeMillis()
    for (entry in payload.entries) {
      if (entry.tags.isEmpty() && entry.description.isBlank()) {
        skipped++
        continue
      }
      val hashTarget = entry.contentHash.takeIf { it.isNotEmpty() }?.let { byHash[it] }
      val titleTarget =
        if (hashTarget == null && entry.title.isNotBlank()) {
          matchByTitle(byTitle[entry.title.lowercase()].orEmpty(), entry.sizeBytes)
        } else {
          null
        }
      val target = hashTarget ?: titleTarget
      if (target != null) {
        store.updateDescriptionAndTags(
          target.id,
          entry.description.ifBlank { target.description },
          mergeTags(target.tags, entry.tags),
          now,
        )
        if (hashTarget != null) matchedByHash++ else matchedByTitle++
      } else {
        store.upsertPendingMeta(
          contentHash = entry.contentHash,
          title = entry.title,
          sizeBytes = entry.sizeBytes,
          tags = entry.tags,
          description = entry.description,
          updatedMs = now,
        )
        pending++
      }
    }
    val (peopleMatched, peoplePending) = restorePeople(context, payload.facePeople)
    Log.i(
      TAG,
      "restore: hash=$matchedByHash title=$matchedByTitle pending=$pending skipped=$skipped " +
        "peopleMatched=$peopleMatched peoplePending=$peoplePending",
    )
    return MetadataRestoreResult(
      matchedByHash,
      matchedByTitle,
      pending,
      skipped,
      payload.entries.size,
      peopleMatched,
      peoplePending,
    )
  }

  /**
   * Restores people names/flags with the rest of gallery metadata: matches backed-up centroids to
   * current clusters one-to-one (cosine >= [FaceDefaults.BACKUP_MATCH_THRESHOLD]), and stores
   * unmatched people as pending so a later face index applies them when a cluster appears.
   */
  internal fun restorePeople(
    context: Context,
    backupPeople: List<FacePersonBackup>,
  ): Pair<Int, Int> {
    val valid = backupPeople.filter { it.centroid.isNotEmpty() && it.hasMetadata() }
    if (valid.isEmpty()) return 0 to 0
    val store = FaceStore(context)
    val backups = valid.map { FaceBackupPerson(it.name, it.locked, it.hidden, it.centroid.toFloatArray()) }
    val currents = store.collectionStates(includeEmpty = false)
    val matches = FaceBackupMatcher.match(backups, currents)
    val matchedIndexes = HashSet<Int>()
    for (match in matches) {
      val person = backups[match.backupIndex]
      val current = currents.firstOrNull { it.id == match.collectionId } ?: continue
      val name = if (current.name.isBlank() && person.name.isNotBlank()) person.name else current.name
      store.updateMeta(
        id = current.id,
        name = name,
        locked = current.locked || person.locked,
        hidden = current.hidden || person.hidden,
      )
      matchedIndexes.add(match.backupIndex)
    }
    var pending = 0
    for ((index, person) in backups.withIndex()) {
      if (index in matchedIndexes) continue
      store.addPending(person, FaceBackupMatcher.pendingKey(person))
      pending++
    }
    return matchedIndexes.size to pending
  }

  private fun FacePersonBackup.hasMetadata(): Boolean =
    name.isNotBlank() || locked || hidden

  /** Named/hidden/locked people collections exported together with media metadata. */
  private fun collectPeople(context: Context): List<FacePersonBackup> =
    FaceStore(context).backupPeople().map { person ->
      FacePersonBackup(
        name = person.name,
        locked = person.locked,
        hidden = person.hidden,
        centroid = person.centroid.toList(),
      )
    }

  private fun matchByTitle(candidates: List<RagItem>, sizeBytes: Long): RagItem? =
    when {
      candidates.isEmpty() -> null
      candidates.size == 1 -> candidates[0]
      sizeBytes > 0 -> candidates.firstOrNull { it.sizeBytes == sizeBytes }
      else -> null
    }

  private fun collectEntries(context: Context): List<MetadataBackupEntry> {
    val store = RagStore(context)
    val out = ArrayList<MetadataBackupEntry>()
    var offset = 0
    while (true) {
      val page = store.metadataPage(PAGE_SIZE, offset)
      if (page.isEmpty()) break
      for (item in page) {
        if (item.tags.isEmpty() && item.description.isBlank()) continue
        out.add(
          MetadataBackupEntry(
            id = item.id,
            contentHash = item.contentHash,
            title = item.title,
            kind = item.kind,
            sizeBytes = item.sizeBytes,
            tags = item.tags,
            description = item.description,
            updatedMs = item.updatedMs,
          )
        )
      }
      offset += page.size
      if (page.size < PAGE_SIZE) break
    }
    return out
  }
}
