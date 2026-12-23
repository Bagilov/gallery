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

import android.content.Context
import android.os.Process
import android.util.Log
import com.google.ai.edge.gallery.services.AgentBackground
import com.google.ai.edge.gallery.services.rag.MediaRagService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Background indexing job for texts, notes and scans: runs in-process (kept alive by
 * [AgentBackground] foreground service) at background thread priority with adaptive pauses.
 * Indexes unindexed/changed text files, PDFs and images (OCR), skips duplicate content and embeds
 * notes queued earlier. Progress is exposed by [status]; the job is resumable via `text_index`.
 */
object TextIndexJob {
  private const val TAG = "AGTextIndexJob"
  internal const val BG_TAG = "text-index-job"

  data class Progress(
    val running: Boolean = false,
    val total: Int = 0,
    val indexed: Int = 0,
    val skipped: Int = 0,
    val duplicates: Int = 0,
    val failed: Int = 0,
    val ocr: Int = 0,
    val remaining: Int = 0,
    val startedAtMs: Long = 0L,
    val lastError: String = "",
  )

  internal val lock = Any()
  @Volatile private var progress = Progress()
  internal var job: Job? = null
  internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  fun progressSnapshot(): Progress = synchronized(lock) { progress }

  fun status(): String {
    val p = synchronized(lock) { progress }
    if (p.total == 0 && !p.running) return "indexing job has not been started"
    val elapsedSec = if (p.startedAtMs > 0) (System.currentTimeMillis() - p.startedAtMs) / 1000 else 0
    return "running=${p.running} total=${p.total} indexed=${p.indexed} skipped=${p.skipped} " +
      "duplicates=${p.duplicates} failed=${p.failed} ocr=${p.ocr} remaining=${p.remaining} " +
      "elapsed=${elapsedSec}s" +
      (if (p.lastError.isNotEmpty()) " error=\"${p.lastError}\"" else "")
  }

  /** Starts (or reports already running) background indexing of sources matching [filter]. */
  suspend fun start(context: Context, filter: TextRagSources.Filter): String {
    val appContext = context.applicationContext
    synchronized(lock) {
      if (progress.running) return "already running: " + status()
    }
    if (TextRagService.embedder(appContext) == null) {
      return "failed: EmbeddingGemma-2 model is not downloaded"
    }
    val store = TextRagStore(appContext)
    val (files, docs) =
      withContext(Dispatchers.IO) {
        TextRagSources.scan(appContext, filter) to store.allDocs()
      }
    val docById = docs.associateBy { it.id }
    val hashOwner =
      docs.filter { it.contentHash.isNotEmpty() }.associate { it.contentHash to it.id }.toMutableMap()
    val pendingNotes =
      docs.filter {
        (it.kind == TextRagFiles.KIND_NOTE || it.source == TextMediaDetector.SOURCE_MEDIA) &&
          (filter.force || it.chunkCount <= 0)
      }
    val candidates =
      withContext(Dispatchers.IO) {
        files
          .filter { entry ->
            if (filter.force) return@filter true
            val existing = docById[entry.docId] ?: return@filter true
            if (existing.text.isBlank() || existing.chunkCount <= 0) return@filter true
            val sig = TextRagFiles.contentSignature(entry.file)
            sig == null || existing.contentHash != sig
          }
          .sortedWith(
            compareBy(
              { it.kind == TextRagFiles.KIND_SCAN },
              { sourceRank(it.source) },
              { it.uri },
            )
          )
      }
    val total = candidates.size + pendingNotes.size
    if (total == 0) {
      return "succeeded: all ${files.size} sources already indexed " +
        "(docs=${store.countDocs()}, chunks=${store.countChunks()})"
    }
    synchronized(lock) {
      progress =
        Progress(
          running = true,
          total = total,
          remaining = total,
          startedAtMs = System.currentTimeMillis(),
        )
    }
    AgentBackground.start(appContext, BG_TAG, "Индексация текстов и сканов…")
    job = scope.launch {
      val oldPriority = Process.getThreadPriority(Process.myTid())
      Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
      var indexed = 0
      var skipped = 0
      var duplicates = 0
      var failed = 0
      var ocr = 0
      var remaining = total
      try {
        for (note in pendingNotes) {
          if (!isActive) break
          val stored = docById[note.id]
          val embedded =
            if (stored != null || note.text.isNotBlank()) {
              TextRagService.embedDoc(appContext, note)
            } else {
              0
            }
          if (embedded > 0) indexed++ else if (embedded == 0) skipped++ else failed++
          remaining--
          publish(indexed, skipped, duplicates, failed, ocr, remaining)
        }
        for (entry in candidates) {
          if (!isActive) break
          try {
            val sig = TextRagFiles.contentSignature(entry.file)
            val owner = if (sig != null) hashOwner[sig] else null
            if (owner != null && owner != entry.docId) {
              duplicates++
            } else {
              val text = TextRagSources.readText(appContext, entry.file, entry.kind, filter.maxPages)
              if (text.isNullOrBlank()) {
                if (entry.kind == TextRagFiles.KIND_SCAN) failed++ else skipped++
              } else {
                val existing = docById[entry.docId]
                val doc =
                  TextDoc(
                    id = entry.docId,
                    uri = entry.uri,
                    kind = entry.kind,
                    title = entry.title,
                    source = entry.source,
                    dateMs = entry.dateMs,
                    text = text,
                    tags = existing?.tags.orEmpty(),
                    contentHash = sig.orEmpty(),
                    sizeBytes = entry.sizeBytes,
                    pageCount = existing?.pageCount ?: 0,
                    chunkCount = 0,
                    updatedMs = System.currentTimeMillis(),
                  )
                val embedded = TextRagService.embedDoc(appContext, doc)
                if (embedded > 0) {
                  indexed++
                  if (entry.kind == TextRagFiles.KIND_SCAN) ocr++
                  if (sig != null) hashOwner[sig] = entry.docId
                } else {
                  failed++
                }
              }
            }
          } catch (e: Exception) {
            Log.w(TAG, "indexing ${entry.uri} failed", e)
            failed++
          }
          remaining--
          publish(indexed, skipped, duplicates, failed, ocr, remaining)
          delay(MediaRagService.idlePauseMs(appContext, MediaRagService.deviceThrottled(appContext)))
        }
        synchronized(lock) { progress = progress.copy(running = false, remaining = remaining) }
      } catch (e: CancellationException) {
        synchronized(lock) { progress = progress.copy(running = false, lastError = "cancelled") }
      } catch (e: Exception) {
        Log.w(TAG, "text indexing job failed", e)
        synchronized(lock) {
          progress = progress.copy(running = false, lastError = e.message ?: "failed")
        }
      } finally {
        Process.setThreadPriority(oldPriority)
        AgentBackground.stop(appContext, BG_TAG)
      }
    }
    val scopeNote =
      listOfNotNull(
        filter.folder.takeIf { it.isNotBlank() }?.let { "folder=$it" },
        "scans=${filter.scans}",
        "text=${filter.text}",
        "max_pages=${filter.maxPages}",
      ).joinToString(", ")
    return "succeeded: started background indexing of $total items " +
      "(files=${candidates.size}, notes=${pendingNotes.size}, $scopeNote); " +
      "poll with text_index_status, stop with text_index_stop"
  }

  private fun sourceRank(source: String): Int =
    when (source) {
      TextRagSources.SOURCE_SANDBOX -> 0
      TextRagSources.SOURCE_DOCUMENTS -> 1
      TextRagSources.SOURCE_DOWNLOAD -> 2
      else -> 3
    }

  internal fun publish(
    indexed: Int,
    skipped: Int,
    duplicates: Int,
    failed: Int,
    ocr: Int,
    remaining: Int,
  ) {
    synchronized(lock) {
      progress =
        progress.copy(
          running = true,
          indexed = indexed,
          skipped = skipped,
          duplicates = duplicates,
          failed = failed,
          ocr = ocr,
          remaining = remaining,
        )
    }
  }

  /** Cancels the running background job. */
  /** Creates fresh running progress (caller must hold [lock]). */
  internal fun setRunningProgress(total: Int) {
    progress = Progress(running = true, total = total, remaining = total, startedAtMs = System.currentTimeMillis())
  }

  internal fun finish(remaining: Int, error: String?) {
    synchronized(lock) {
      progress =
        progress.copy(
          running = false,
          remaining = remaining,
          lastError = error ?: progress.lastError,
        )
    }
  }

  fun stop(context: Context): String {
    val running = synchronized(lock) { progress.running }
    job?.cancel()
    job = null
    synchronized(lock) { progress = progress.copy(running = false, lastError = "stopped") }
    AgentBackground.stop(context.applicationContext, BG_TAG)
    return if (running) "succeeded: text indexing job stopped" else "no text indexing job running"
  }
}
