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
import android.net.Uri
import android.os.Process
import android.util.Log
import com.google.ai.edge.gallery.services.AgentBackground
import com.google.ai.edge.gallery.services.rag.MediaRagService
import com.google.ai.edge.gallery.services.rag.RagStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * OCR pipeline for selected photos from the media RAG index: reads the MediaStore image, recognizes
 * text with offline Tesseract, chunks/embeds it with EmbeddingGemma and stores a text RAG scan
 * document (`source=media`). Shares progress/stop with [TextIndexJob].
 */
object TextMediaOcrJob {
  private const val TAG = "AGTextMediaOcrJob"

  /**
   * OCRs selected photos from the media RAG index (`img_*` ids) and stores them as text RAG scans.
   * Shares progress/stop with the file indexing job.
   */
  suspend fun start(context: Context, mediaIds: List<String>): String {
    val appContext = context.applicationContext
    synchronized(TextIndexJob.lock) {
      if (TextIndexJob.progressSnapshot().running) {
        return "failed: another text indexing job is running (wait or stop it)"
      }
    }
    if (mediaIds.isEmpty()) return "failed: no photos selected"
    if (!TextOcr.isSupported(appContext)) return "failed: OCR is unavailable"
    val mediaStore = RagStore(appContext)
    val store = TextRagStore(appContext)
    val (items, docs) =
      withContext(Dispatchers.IO) {
        mediaIds.distinct().mapNotNull { mediaStore.get(it) }.filter { it.kind == "image" } to
          store.allDocs().associateBy { it.id }
      }
    if (items.isEmpty()) return "failed: no matching photos in the media index"
    val pending =
      items.filter { item ->
        val existing = docs[TextMediaDetector.docIdFor(item.id)]
        existing == null || existing.text.isBlank() || existing.contentHash != sourceVersion(item)
      }
    if (pending.isEmpty()) {
      for (item in items) TextMediaDetector.markStatus(appContext, item.id, TextMediaDetector.STATUS_RECOGNIZED)
      return "succeeded: all ${items.size} selected photos are already recognized and indexed"
    }
    synchronized(TextIndexJob.lock) {
      TextIndexJob.setRunningProgress(total = pending.size)
    }
    AgentBackground.start(appContext, TextIndexJob.BG_TAG, "Распознавание текста на фото…")
    TextIndexJob.job = TextIndexJob.scope.launch {
      val oldPriority = Process.getThreadPriority(Process.myTid())
      Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
      var indexed = 0
      var failed = 0
      var remaining = pending.size
      try {
        for (item in pending) {
          if (!isActive) break
          try {
            val text =
              TextOcr.extractUri(appContext, Uri.parse(item.uri))
                ?.trim()
                ?.take(TextRagSources.MAX_STORED_TEXT_CHARS)
            if (text.isNullOrBlank()) {
              failed++
              TextMediaDetector.markStatus(appContext, item.id, TextMediaDetector.STATUS_FAILED)
            } else {
              val docId = TextMediaDetector.docIdFor(item.id)
              val existing = docs[docId]
              val doc =
                TextDoc(
                  id = docId,
                  uri = item.uri,
                  kind = TextRagFiles.KIND_SCAN,
                  title = item.title,
                  source = TextMediaDetector.SOURCE_MEDIA,
                  dateMs = item.dateMs,
                  text = text,
                  tags = existing?.tags?.takeIf { it.isNotEmpty() } ?: listOf("ocr"),
                  contentHash = sourceVersion(item),
                  sizeBytes = item.sizeBytes,
                  pageCount = 1,
                  chunkCount = 0,
                  updatedMs = System.currentTimeMillis(),
                )
              val embedded = TextRagService.embedDoc(appContext, doc)
              if (embedded <= 0) {
                // Keep the OCR text even without the embedder; text_index embeds it later.
                store.upsertDoc(doc.copy(chunkCount = 0))
              }
              indexed++
              TextMediaDetector.markStatus(appContext, item.id, TextMediaDetector.STATUS_RECOGNIZED)
            }
          } catch (e: Exception) {
            Log.w(TAG, "OCR failed for media ${item.id}", e)
            failed++
            TextMediaDetector.markStatus(appContext, item.id, TextMediaDetector.STATUS_FAILED)
          }
          remaining--
          TextIndexJob.publish(indexed, 0, 0, failed, indexed, remaining)
          delay(MediaRagService.idlePauseMs(appContext, MediaRagService.deviceThrottled(appContext)))
        }
        TextIndexJob.finish(remaining, error = null)
      } catch (e: CancellationException) {
        TextIndexJob.finish(remaining, error = "cancelled")
      } catch (e: Exception) {
        Log.w(TAG, "media OCR job failed", e)
        TextIndexJob.finish(remaining, error = e.message ?: "failed")
      } finally {
        Process.setThreadPriority(oldPriority)
        AgentBackground.stop(appContext, TextIndexJob.BG_TAG)
      }
    }
    return "succeeded: started OCR of ${pending.size} photos " +
      "(progress in text_index_status, stop with text_index_stop)"
  }

  private fun sourceVersion(item: com.google.ai.edge.gallery.services.rag.RagItem): String =
    "${item.updatedMs}:${item.sizeBytes}:${item.contentHash.take(16)}"

}
