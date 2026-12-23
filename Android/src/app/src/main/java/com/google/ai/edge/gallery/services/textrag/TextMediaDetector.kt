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
import android.util.Log
import com.google.ai.edge.gallery.services.rag.RagItem
import com.google.ai.edge.gallery.services.rag.RagStore
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Detects photos that likely contain text (screenshots, scans, notes, pages) by comparing media
 * image embeddings with text prompt embeddings in the shared EmbeddingGemma space (max cosine over
 * several positive prompts, minus the strongest negative prompt as a margin). Candidates are
 * persisted in `text_rag.db` with statuses candidate / recognized / dismissed / failed so the UI
 * can offer OCR once and remember the user's decision.
 */
object TextMediaDetector {
  const val SOURCE_MEDIA = "media"
  const val STATUS_CANDIDATE = "candidate"
  const val STATUS_RECOGNIZED = "recognized"
  const val STATUS_DISMISSED = "dismissed"
  const val STATUS_FAILED = "failed"

  const val DETECTOR_VERSION = 1

  /** Calibrated on real gallery photos; tune together with [MIN_MARGIN]. */
  const val THRESHOLD = 0.58
  const val MIN_MARGIN = 0.0

  private val PROMPTS =
    listOf(
      "a screenshot containing readable text, messages or a document",
      "a photograph of a printed document or book page with text",
      "a photograph of handwritten notes on paper",
      "a scanned page of a document containing text",
      "a photograph of a computer or phone screen displaying text",
      "a photograph of a form, receipt or invoice containing text",
    )

  private val NEGATIVE_PROMPTS =
    listOf(
      "an ordinary landscape or nature photograph without any text",
      "a portrait or everyday object photo without text",
    )

  private const val CACHE_TTL_MS = 15_000L

  data class Candidate(
    val mediaId: String,
    val item: RagItem,
    val score: Double,
    val prompt: String,
  )

  @Volatile private var lastRefreshMs = 0L
  @Volatile private var cached: List<Candidate> = emptyList()

  fun docIdFor(mediaId: String): String = "media_$mediaId"

  /** Recomputes (or returns a recent cached) list of OCR candidates from the media index. */
  suspend fun refresh(context: Context, force: Boolean = false): List<Candidate> {
    val now = System.currentTimeMillis()
    if (!force && now - lastRefreshMs < CACHE_TTL_MS) return cached
    val result = withContext(Dispatchers.IO) { detect(context.applicationContext) }
    cached = result
    lastRefreshMs = System.currentTimeMillis()
    return result
  }

  /** Marks candidates as dismissed so they are not offered again. */
  fun dismiss(context: Context, mediaIds: List<String>) {
    val store = TextRagStore(context)
    for (id in mediaIds) store.updateCandidateStatus(id, STATUS_DISMISSED)
    lastRefreshMs = 0L
  }

  /** Marks a candidate as recognized or failed (called after OCR finishes). */
  fun markStatus(context: Context, mediaId: String, status: String) {
    TextRagStore(context).updateCandidateStatus(mediaId, status)
    lastRefreshMs = 0L
  }

  private fun detect(context: Context): List<Candidate> {
    val media = runCatching { RagStore(context).all() }.getOrDefault(emptyList())
    val images = media.filter { it.kind == "image" && it.embedding.isNotEmpty() }
    if (images.isEmpty()) return emptyList()
    val emb = TextRagService.embedder(context) ?: return emptyList()
    val positive =
      PROMPTS.mapNotNull { prompt ->
        runCatching { emb.generateTextEmbedding(prompt) }.getOrNull()?.let(::normalize)?.let {
          prompt to it
        }
      }
    if (positive.isEmpty()) return emptyList()
    val negative =
      NEGATIVE_PROMPTS.mapNotNull { prompt ->
        runCatching { emb.generateTextEmbedding(prompt) }.getOrNull()?.let(::normalize)
      }
    val store = TextRagStore(context)
    val existing = store.allCandidates().associateBy { it.mediaId }
    val now = System.currentTimeMillis()
    val out = ArrayList<Candidate>()
    for (item in images) {
      val prior = existing[item.id]
      if (store.getDoc(docIdFor(item.id)) != null) {
        if (prior?.status != STATUS_RECOGNIZED) {
          store.upsertCandidate(
            MediaCandidateRow(item.id, prior?.score ?: 1.0, prior?.prompt.orEmpty(), STATUS_RECOGNIZED, now)
          )
        }
        continue
      }
      if (prior?.status == STATUS_DISMISSED) continue
      val vec = normalize(item.embedding)
      val (best, bestPrompt) = TextRagFiles.bestPromptScore(vec, positive)
      val neg = negative.maxOfOrNull { dot(vec, it) } ?: 0.0
      if (best >= THRESHOLD && best - neg >= MIN_MARGIN) {
        store.upsertCandidate(MediaCandidateRow(item.id, best, bestPrompt, STATUS_CANDIDATE, now))
        out.add(Candidate(item.id, item, best, bestPrompt))
      } else if (prior != null && prior.status == STATUS_CANDIDATE) {
        store.deleteCandidate(item.id)
      }
    }
    Log.i(TAG, "text-like photo candidates: ${out.size} of ${images.size}")
    return out.sortedByDescending { it.score }
  }

  private fun normalize(v: FloatArray): FloatArray {
    var norm = 0.0
    for (x in v) norm += x * x
    if (norm <= 0.0) return v
    val inv = (1.0 / sqrt(norm)).toFloat()
    return FloatArray(v.size) { v[it] * inv }
  }

  private fun dot(a: FloatArray, b: FloatArray): Double {
    val n = minOf(a.size, b.size)
    var sum = 0.0
    for (i in 0 until n) sum += a[i] * b[i]
    return sum
  }

  private const val TAG = "AGTextMediaDetector"
}
