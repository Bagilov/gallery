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

import android.app.ActivityManager
import android.content.ContentUris
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import com.google.ai.edge.gallery.data.Accelerator
import com.google.ai.edge.gallery.data.ModelRegistry
import com.google.ai.edge.gallery.services.photo.PhotoDescriptionService
import com.google.ai.edge.gallery.services.semanticretrieval.GemmaEmbeddingModelStore
import com.google.ai.edge.gallery.services.semanticretrieval.OnDeviceEmbedder
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Media RAG module for the agent: indexes all photos and videos from MediaStore (EmbeddingGemma-2
 * image embeddings on CPU + metadata), supports semantic text search over the index, manual tags
 * and vision-model auto-tagging (local Gemma-4). Index lives in [RagStore] (`media_rag.db`).
 */
object MediaRagService {
  private const val TAG = "AGMediaRag"
  private const val THUMB_SIZE = 512
  private const val MAX_LIMIT = 200
  // Soft budget per media_index call so one tool call cannot block the phone for minutes.
  private const val INDEX_BUDGET_MS = 40_000L
  // Adaptive pause between items: heavier when the user is in the app or the device is warm/low.
  private const val IDLE_FOREGROUND_MS = 350L
  private const val IDLE_BACKGROUND_MS = 20L
  private const val IDLE_THROTTLED_MS = 1_200L
  private const val MAX_AUTO_TAG = 5
  private const val TAG_PROMPT =
    "Кратко опиши, что на фото, и придумай 3-5 коротких тегов (на языке пользователя). " +
      "Формат ответа строго две строки: первая — теги через запятую, вторая — описание в одном предложении."

  private data class MediaEntry(
    val id: String,
    val uri: Uri,
    val kind: String,
    val title: String,
    val dateMs: Long,
  )

  private fun embedder(context: Context): OnDeviceEmbedder? {
    val model = ModelRegistry.findFirst { it.name.contains("EmbeddingGemma", ignoreCase = true) }
      ?: return null
    val installed = runCatching { File(model.getPath(context)).exists() }.getOrDefault(false)
    if (!installed) return null
    return GemmaEmbeddingModelStore.getOrCreateEmbedder(
      modelPath = model.getPath(context),
      accelerator = Accelerator.CPU,
      context = context,
      visionAccelerator = Accelerator.CPU,
    )
  }

  /** Indexes up to [limit] newest photos/videos (skips already indexed unless [force]). */
  suspend fun indexAll(
    context: Context,
    limit: Int,
    videos: Boolean,
    force: Boolean,
  ): String {
    val emb = embedder(context) ?: return "failed: EmbeddingGemma model is not downloaded"
    val max = limit.coerceIn(1, MAX_LIMIT)
    val entries = withContext(Dispatchers.IO) { queryMedia(context, videos, max) }
    if (entries.isEmpty()) return "succeeded: no media found (grant photo/video access first)"
    val store = RagStore(context)
    var indexed = 0
    var skipped = 0
    var failed = 0
    var processed = 0
    var remaining = 0
    val startedAt = SystemClock.elapsedRealtime()
    val throttled = deviceThrottled(context)
    val oldPriority = Process.getThreadPriority(Process.myTid())
    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
    try {
      for ((i, entry) in entries.withIndex()) {
        // Stop at the time budget after at least one item; the caller continues on the next call.
        if (processed > 0 && SystemClock.elapsedRealtime() - startedAt >= INDEX_BUDGET_MS) {
          remaining = entries.size - i
          break
        }
        processed++
        val existing = store.get(entry.id)
        if (!force && existing != null && existing.dateMs == entry.dateMs) {
          skipped++
          delay(BACKGROUND_PACE_MS)
          continue
        }
        try {
          val bytes = withContext(Dispatchers.IO) { loadJpegBytes(context, entry.uri) } ?: run {
            failed++
            null
          } ?: continue
          val embedding = withContext(Dispatchers.IO) { emb.generateImageEmbedding(bytes) }
          if (embedding == null || embedding.isEmpty()) {
            failed++
            continue
          }
          store.upsert(
            RagItem(
              id = entry.id,
              uri = entry.uri.toString(),
              kind = entry.kind,
              title = entry.title,
              dateMs = entry.dateMs,
              description = existing?.description.orEmpty(),
              tags = existing?.tags.orEmpty(),
              embedding = embedding,
              updatedMs = System.currentTimeMillis(),
            )
          )
          indexed++
        } catch (e: Exception) {
          Log.w(TAG, "indexing ${entry.id} failed", e)
          failed++
        }
        // Dynamic pacing: yield to the user when the app is in the foreground or when the device
        // is warm / battery is low, so indexing never makes the phone feel laggy.
        delay(idlePauseMs(context, throttled))
      }
    } finally {
      Process.setThreadPriority(oldPriority)
    }
    val suffix =
      if (remaining > 0) "; remaining≈$remaining — call media_index again to continue" else ""
    return "succeeded: indexed=$indexed skipped=$skipped failed=$failed total=${store.count()}$suffix"
  }

  private const val BACKGROUND_PACE_MS = 30L

  /** Pause between items based on foreground state and device condition (thermal / battery). */
  private fun idlePauseMs(context: Context, throttled: Boolean): Long =
    when {
      throttled -> IDLE_THROTTLED_MS
      isAppForeground() -> IDLE_FOREGROUND_MS
      else -> IDLE_BACKGROUND_MS
    }

  private fun isAppForeground(): Boolean {
    return try {
      val info = ActivityManager.RunningAppProcessInfo()
      ActivityManager.getMyMemoryState(info)
      info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
    } catch (e: Exception) {
      true
    }
  }

  private fun deviceThrottled(context: Context): Boolean {
    return try {
      val pm = context.getSystemService(PowerManager::class.java)
      val thermal = pm?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
      val bm = context.getSystemService(BatteryManager::class.java)
      val battery = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
      thermal >= PowerManager.THERMAL_STATUS_MODERATE || battery in 1..15
    } catch (e: Exception) {
      false
    }
  }

  /** Semantic search over the indexed media; optional exact [tag] filter. */
  suspend fun search(context: Context, query: String, topK: Int, tag: String): String {
    if (query.isBlank()) return "failed: query is required"
    val emb = embedder(context) ?: return "failed: EmbeddingGemma model is not downloaded"
    val queryEmbedding =
      withContext(Dispatchers.IO) { emb.generateTextEmbedding(query) }
        ?: return "failed: could not embed the query text"
    val store = RagStore(context)
    val items = store.all()
    if (items.isEmpty()) return "failed: index is empty; call media_index first"
    val scored =
      items
        .filter { item -> tag.isBlank() || item.tags.any { it.equals(tag, ignoreCase = true) } }
        .map { item -> item to cosine(queryEmbedding, item.embedding) }
        .sortedByDescending { it.second }
        .take(topK.coerceIn(1, 50))
    if (scored.isEmpty()) return "no matches (tag='$tag')"
    return "succeeded\n" + scored.joinToString("\n") { (item, score) -> formatItem(item, score) }
  }

  /** Sets (replace) or appends (append=true) tags on an indexed item. */
  fun tag(context: Context, id: String, tags: List<String>, append: Boolean): String {
    val store = RagStore(context)
    val item = store.get(id) ?: return "failed: no indexed media with id '$id' (use media_list)"
    val clean = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (clean.isEmpty()) return "failed: tags are empty"
    val merged = if (append) (item.tags + clean).distinct() else clean
    store.updateTags(id, merged, System.currentTimeMillis())
    return "succeeded: $id tags=[${merged.joinToString(", ")}]"
  }

  /** Auto-tags items (given [ids], otherwise untagged ones) using the local vision model. */
  suspend fun autoTag(context: Context, ids: List<String>, limit: Int): String {
    val store = RagStore(context)
    val max = limit.coerceIn(1, MAX_AUTO_TAG)
    val targets =
      if (ids.isNotEmpty()) {
        ids.mapNotNull { store.get(it) }.take(max)
      } else {
        store.all().filter { it.tags.isEmpty() }.take(max)
      }
    if (targets.isEmpty()) return "failed: nothing to tag (index media first or pass ids)"
    var done = 0
    var failed = 0
    for (item in targets) {
      val bitmap = withContext(Dispatchers.IO) { loadBitmap(context, Uri.parse(item.uri)) }
      if (bitmap == null) {
        failed++
        continue
      }
      val reply = PhotoDescriptionService.caption(context, bitmap, TAG_PROMPT)
      if (reply.isNullOrBlank()) {
        failed++
        continue
      }
      val (tags, description) = parseTagsAndDescription(reply)
      if (tags.isEmpty()) {
        failed++
        continue
      }
      store.updateDescriptionAndTags(item.id, description, tags, System.currentTimeMillis())
      done++
      // Pause between vision calls so the device stays responsive for the user.
      delay(idlePauseMs(context, deviceThrottled(context)))
    }
    return "succeeded: auto-tagged=$done failed=$failed"
  }

  /** Lists indexed items (optionally filtered by tag). */
  fun list(context: Context, tag: String, limit: Int): String {
    val store = RagStore(context)
    val items =
      store.all().filter { item ->
        tag.isBlank() || item.tags.any { it.equals(tag, ignoreCase = true) }
      }.take(limit.coerceIn(1, 100))
    if (items.isEmpty()) return "no indexed media" + (if (tag.isNotBlank()) " with tag '$tag'" else "")
    return "succeeded (total=${store.count()})\n" +
      items.joinToString("\n") { item -> formatItem(item, null) }
  }

  /** Parses the two-line tagger reply: first line tags, second line description. */
  internal fun parseTagsAndDescription(reply: String): Pair<List<String>, String> {
    val lines =
      reply.lines().map { it.trim() }.filter { it.isNotEmpty() }
        .map { it.removePrefix("TAGS:").removePrefix("Tags:").trim() }
    if (lines.isEmpty()) return emptyList<String>() to ""
    val tags =
      lines.first()
        .split(',', ';')
        .map { it.trim().trimStart('#', '-', '*').trim() }
        .filter { it.isNotEmpty() && it.length <= 40 }
        .distinct()
        .take(8)
    val description = lines.drop(1).joinToString(" ").trim()
    return tags to description
  }

  internal fun cosine(a: FloatArray, b: FloatArray): Double {
    val n = minOf(a.size, b.size)
    var dot = 0.0
    var na = 0.0
    var nb = 0.0
    for (i in 0 until n) {
      dot += a[i] * b[i]
      na += a[i] * a[i]
      nb += b[i] * b[i]
    }
    val denom = sqrt(na) * sqrt(nb)
    return if (denom == 0.0) 0.0 else dot / denom
  }

  private fun formatItem(item: RagItem, score: Double?): String {
    val s = if (score != null) " | score=" + String.format(java.util.Locale.US, "%.3f", score) else ""
    val tags = if (item.tags.isEmpty()) "[]" else "[${item.tags.joinToString(", ")}]"
    val desc = if (item.description.isNotBlank()) " | \"${item.description.take(160)}\"" else ""
    return "- ${item.id} | ${item.kind} | \"${item.title}\"$s | tags=$tags | uri=${item.uri}$desc"
  }

  private fun queryMedia(context: Context, videos: Boolean, limit: Int): List<MediaEntry> {
    val out = ArrayList<MediaEntry>()
    val collections =
      if (videos) {
        listOf(
          "img" to MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
          "vid" to MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        )
      } else {
        listOf("img" to MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
      }
    val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_MODIFIED)
    // No SQL LIMIT in sortOrder: some MediaStore implementations (ColorOS) reject it.
    val sort = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
    for ((prefix, collection) in collections) {
      try {
        context.contentResolver.query(collection, projection, null, null, sort)?.use { c ->
          val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
          val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
          val dateIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
          while (c.moveToNext() && out.size < limit) {
            val mediaId = c.getLong(idIdx)
            out.add(
              MediaEntry(
                id = "${prefix}_$mediaId",
                uri = ContentUris.withAppendedId(collection, mediaId),
                kind = if (prefix == "vid") "video" else "image",
                title = c.getString(nameIdx) ?: "${prefix}_$mediaId",
                dateMs = c.getLong(dateIdx) * 1000L,
              )
            )
          }
        }
      } catch (e: Exception) {
        Log.w(TAG, "media query failed ($prefix): ${e.message}")
      }
    }
    return out.sortedByDescending { it.dateMs }.take(limit)
  }

  private fun loadJpegBytes(context: Context, uri: Uri): ByteArray? {
    val bitmap = loadBitmap(context, uri) ?: return null
    val out = ByteArrayOutputStream()
    return if (bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)) out.toByteArray() else null
  }

  private fun loadBitmap(context: Context, uri: Uri): Bitmap? =
    try {
      context.contentResolver.loadThumbnail(uri, Size(THUMB_SIZE, THUMB_SIZE), null)
    } catch (e: Exception) {
      try {
        context.contentResolver.openInputStream(uri)?.use { stream ->
          BitmapFactory.decodeStream(stream)
        }
      } catch (e2: Exception) {
        null
      }
    }
}
