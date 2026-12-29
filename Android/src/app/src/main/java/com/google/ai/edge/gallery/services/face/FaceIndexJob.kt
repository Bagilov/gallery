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
import android.os.Process
import android.util.Log
import com.google.ai.edge.gallery.services.AgentBackground
import com.google.ai.edge.gallery.services.rag.MediaRagService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Background face indexing job: scans photos from MediaStore, detects faces, embeds them and
 * clusters online into people collections. Resumable: already processed photos with the same
 * DATE_MODIFIED are skipped; force reindexes them. Kept alive by [AgentBackground].
 */
object FaceIndexJob {
  data class Progress(
    val running: Boolean = false,
    val total: Int = 0,
    val processed: Int = 0,
    val faces: Int = 0,
    val failed: Int = 0,
    val remaining: Int = 0,
    val startedAtMs: Long = 0L,
    val lastError: String = "",
  )

  private const val TAG = "AGFaceIndexJob"
  private const val BACKGROUND_TAG = "face-index-job"
  private val lock = Any()
  @Volatile private var progress = Progress()
  private var job: kotlinx.coroutines.Job? = null
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /** Returns a consistent snapshot of the current indexing progress for UI rendering. */
  fun snapshot(): Progress = progress

  fun status(): String {
    val p = progress
    if (p.total == 0 && !p.running) return "face indexing job has not been started"
    val elapsedSec = if (p.startedAtMs > 0) (System.currentTimeMillis() - p.startedAtMs) / 1000 else 0
    return "running=${p.running} total=${p.total} processed=${p.processed} faces=${p.faces} " +
      "failed=${p.failed} remaining=${p.remaining} elapsed=${elapsedSec}s" +
      (if (p.lastError.isNotEmpty()) " error=\"${p.lastError}\"" else "")
  }

  /** Starts background face indexing of all unprocessed/changed photos matching [filter]. */
  fun start(context: Context, filter: FaceFilter): String {
    val appContext = context.applicationContext
    synchronized(lock) {
      if (progress.running) return "already running: " + status()
    }
    val entries =
      MediaRagService.queryMedia(
        appContext,
        MediaRagService.MediaFilter(
          videos = false,
          force = filter.force,
          folder = filter.folder.trim(),
          dateFromMs = filter.dateFromMs,
          dateToMs = filter.dateToMs,
        ),
      )
    if (entries.isEmpty()) {
      return "succeeded: no photos found (grant photo access first)"
    }
    val store = FaceStore(appContext)
    val known = store.mediaDates()
    val candidates = entries.filter { filter.force || known[it.id] != it.dateMs }
    if (candidates.isEmpty()) {
      return "succeeded: all ${entries.size} photos are already processed for faces"
    }
    synchronized(lock) {
      progress =
        Progress(
          running = true,
          total = candidates.size,
          remaining = candidates.size,
          startedAtMs = System.currentTimeMillis(),
        )
    }
    AgentBackground.start(appContext, BACKGROUND_TAG, "Индексация лиц…")
    job =
      scope.launch {
        val oldPriority = Process.getThreadPriority(Process.myTid())
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        var pipeline: FacePipeline? = null
        var processed = 0
        var facesTotal = 0
        var failed = 0
        var remaining = candidates.size
        try {
          pipeline = FacePipeline(appContext)
          val clusterer = FaceClusterer()
          for (entry in candidates) {
            if (!isActive) break
            try {
              val embeddings = pipeline.processUri(appContext, entry.uri)
              val affected = store.deleteFacesOfMedia(entry.id)
              if (affected.isNotEmpty()) store.recomputeCollections(affected)
              assignFaces(store, clusterer, entry.id, embeddings)
              store.recordMedia(
                entry.id,
                entry.uri.toString(),
                entry.title,
                entry.dateMs,
                entry.bucket,
                entry.sizeBytes,
                embeddings.size,
              )
              facesTotal += embeddings.size
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              Log.w(TAG, "face indexing ${entry.id} failed", e)
              failed++
              runCatching {
                val affected = store.deleteFacesOfMedia(entry.id)
                if (affected.isNotEmpty()) store.recomputeCollections(affected)
                store.recordMedia(
                  entry.id,
                  entry.uri.toString(),
                  entry.title,
                  entry.dateMs,
                  entry.bucket,
                  entry.sizeBytes,
                  0,
                  e.message ?: e.javaClass.simpleName,
                )
              }
            }
            processed++
            remaining--
            synchronized(lock) {
              progress =
                progress.copy(
                  processed = processed,
                  faces = facesTotal,
                  failed = failed,
                  remaining = remaining,
                )
            }
            delay(MediaRagService.idlePauseMs(appContext, MediaRagService.deviceThrottled(appContext)))
          }
          synchronized(lock) { progress = progress.copy(running = false, remaining = remaining) }
        } catch (e: CancellationException) {
          synchronized(lock) { progress = progress.copy(running = false, lastError = "cancelled") }
        } catch (e: Exception) {
          Log.e(TAG, "face indexing job failed", e)
          synchronized(lock) {
            progress =
              progress.copy(
                running = false,
                lastError = e.message ?: e.javaClass.simpleName,
              )
          }
        } finally {
          runCatching { pipeline?.close() }
          Process.setThreadPriority(oldPriority)
          AgentBackground.stop(appContext, BACKGROUND_TAG)
        }
      }
    return "succeeded: started background face indexing of ${candidates.size} photos " +
      "(total matched=${entries.size}); poll with face_index_status, stop with face_index_stop"
  }

  /** Assigns each face of one photo to an existing person or creates a new collection. */
  private fun assignFaces(
    store: FaceStore,
    clusterer: FaceClusterer,
    mediaId: String,
    embeddings: List<FaceEmbedding>,
  ) {
    if (embeddings.isEmpty()) return
    val states = store.collectionStates(includeEmpty = false).associateBy { it.id }.toMutableMap()
    val pending = store.pendingPeople().toMutableList()
    val usedCollections = HashSet<Long>()
    val usedPending = HashSet<String>()
    for ((index, face) in embeddings.withIndex()) {
      val chosen =
        clusterer.bestMatch(face.embedding, states.values.toList(), excludeIds = usedCollections)
      if (chosen != null) {
        usedCollections.add(chosen.id)
        val updated = clusterer.updatedCentroid(chosen, face.embedding)
        store.insertFace(mediaId, index, face, chosen.id)
        store.updateCentroid(chosen.id, updated)
        states[chosen.id] = chosen.copy(centroid = updated, count = chosen.count + 1)
        continue
      }
      val restored =
        pending
          .filter { it.key !in usedPending }
          .map { it to FaceClusterer.cosine(face.embedding, it.centroid) }
          .filter { it.second >= FaceDefaults.BACKUP_MATCH_THRESHOLD }
          .maxByOrNull { it.second }
          ?.first
      val name = restored?.name.orEmpty()
      val id =
        store.createCollection(
          name = name,
          centroid = face.embedding,
          locked = restored?.locked ?: false,
          hidden = restored?.hidden ?: false,
        )
      if (restored != null) {
        store.deletePending(restored.key)
        usedPending.add(restored.key)
        pending.removeAll { it.key == restored.key }
      }
      usedCollections.add(id)
      store.insertFace(mediaId, index, face, id)
      states[id] =
        CollectionState(
          id = id,
          centroid = face.embedding,
          count = 1,
          name = name,
          locked = restored?.locked ?: false,
          hidden = restored?.hidden ?: false,
        )
    }
  }

  /** Cancels the running background job. */
  fun stop(context: Context): String {
    val running = synchronized(lock) { progress.running }
    job?.cancel()
    job = null
    synchronized(lock) { progress = progress.copy(running = false, lastError = "stopped") }
    AgentBackground.stop(context.applicationContext, BACKGROUND_TAG)
    return if (running) "succeeded: face indexing job stopped" else "no face indexing job running"
  }
}
