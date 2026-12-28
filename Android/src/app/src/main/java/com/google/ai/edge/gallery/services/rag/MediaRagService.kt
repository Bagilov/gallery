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
import android.content.ContentValues
import android.content.Intent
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
import com.google.ai.edge.gallery.services.AgentBackground
import com.google.ai.edge.gallery.services.photo.PhotoDescriptionService
import com.google.ai.edge.gallery.services.semanticretrieval.GemmaEmbeddingModelStore
import com.google.ai.edge.gallery.services.semanticretrieval.OnDeviceEmbedder
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Media RAG module for the agent: indexes all photos and videos from MediaStore (EmbeddingGemma-2
 * image embeddings on CPU + metadata), supports semantic text search over the index, manual tags
 * and vision-model auto-tagging (local Gemma-4). Index lives in [RagStore] (`media_rag.db`).
 */
object MediaRagService {
  private const val TAG = "AGMediaRag"
  private const val THUMB_SIZE = 512
  // Soft budget per media_index call so one tool call cannot block the phone for minutes.
  // Adaptive pause between items: heavier when the user is in the app or the device is warm/low.
  private const val IDLE_FOREGROUND_MS = 350L
  private const val IDLE_BACKGROUND_MS = 20L
  private const val IDLE_THROTTLED_MS = 1_200L
  private const val MAX_AUTO_TAG = 5
  private const val TAG_PROMPT =
    "Кратко опиши, что на фото, и придумай 3-5 коротких тегов (на языке пользователя). " +
      "Формат ответа строго две строки: первая — теги через запятую, вторая — описание в одном предложении."

  internal data class MediaEntry(
    val id: String,
    val uri: Uri,
    val kind: String,
    val title: String,
    val dateMs: Long,
    val bucket: String,
    val relativePath: String,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
  )

  /** Optional filter chosen by the user/agent when indexing or inspecting the library. */
  data class MediaFilter(
    val videos: Boolean = true,
    val force: Boolean = false,
    val folder: String = "",
    val dateFromMs: Long = 0L,
    val dateToMs: Long = 0L,
  )

  internal fun embedder(context: Context): OnDeviceEmbedder? {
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

  /** Pause between items based on foreground state and device condition (thermal / battery). */
  internal fun idlePauseMs(context: Context, throttled: Boolean): Long =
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

  internal fun deviceThrottled(context: Context): Boolean {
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

  /**
   * Library overview for the agent: total photos/videos, folders (buckets) with counts, date range
   * and how many items are already indexed. Lets the agent inspect the library first and pass a
   * folder/date filter to media_index when the user's instruction asks for one.
   */
  suspend fun libraryInfo(context: Context, videos: Boolean): String {
    val entries = withContext(Dispatchers.IO) { queryMedia(context, MediaFilter(videos = videos)) }
    if (entries.isEmpty()) return "succeeded: no media found (grant photo/video access first)"
    val images = entries.count { it.kind == "image" }
    val vids = entries.count { it.kind == "video" }
    val folders =
      entries.groupingBy { it.bucket.ifBlank { it.relativePath.ifBlank { "(root)" } } }.eachCount()
    val indexed = withContext(Dispatchers.IO) { RagStore(context).count() }
    val dates = entries.map { it.dateMs }
    val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
    val top = folders.entries.sortedByDescending { it.value }.take(20)
      .joinToString("\n") { "  - ${it.key}: ${it.value}" }
    return buildString {
      append("succeeded: library images=$images videos=$vids indexed_total=$indexed\n")
      append("folders (top ${top.count { it == '\n' } + 1}):\n").append(top)
      append("\nnewest=${fmt.format(java.util.Date(dates.maxOrNull() ?: 0))}")
      append(" oldest=${fmt.format(java.util.Date(dates.minOrNull() ?: 0))}")
    }
  }

  /**
   * Returns the subset of [items] that are currently marked as favorites in MediaStore
   * (`IS_FAVORITE=1`) — used by the duplicate recommendation to protect favorites.
   */
  suspend fun favoriteIds(context: Context, items: List<RagItem>): Set<String> =
    withContext(Dispatchers.IO) {
      val out = mutableSetOf<String>()
      for (item in items) {
        runCatching {
            context.contentResolver
              .query(Uri.parse(item.uri), arrayOf(MediaStore.MediaColumns.IS_FAVORITE), null, null, null)
              ?.use { c -> if (c.moveToFirst() && c.getInt(0) == 1) out.add(item.id) }
          }
          .onFailure { Log.w(TAG, "favorite check failed for ${item.id}: ${it.message}") }
      }
      out
    }

  /** One search result for the in-app AI Gallery. */
  data class ScoredItem(val item: RagItem, val score: Double?)

  /** Outcome of a gallery search: an error message, or matched items (null error). */
  data class SearchOutcome(val error: String?, val items: List<ScoredItem>)

  /** One page of gallery items (newest first, metadata only) and whether more rows exist. */
  data class GalleryPage(val items: List<ScoredItem>, val hasMore: Boolean)

  /**
   * Keeps search hits with cosine similarity at least [minScore], preserving ranking, and caps
   * the result to [limit]. Items without a score (plain listings) are excluded.
   */
  fun filterByScore(
    items: List<ScoredItem>,
    minScore: Double,
    limit: Int = 200,
  ): List<ScoredItem> =
    items.filter { (it.score ?: 0.0) >= minScore }.take(limit.coerceIn(1, 500))

  /**
   * Loads one page of indexed media for browsing in the AI Gallery without reading embeddings, so
   * the first screen of photos is available immediately and further pages can be appended.
   */
  suspend fun galleryPage(
    context: Context,
    tag: String = "",
    limit: Int = 60,
    offset: Int = 0,
  ): GalleryPage =
    withContext(Dispatchers.IO) {
      val safeLimit = limit.coerceIn(1, 200)
      val rows = RagStore(context).metadataPage(safeLimit + 1, offset.coerceAtLeast(0), tag)
      val hasMore = rows.size > safeLimit
      GalleryPage(rows.take(safeLimit).map { ScoredItem(it, null) }, hasMore)
    }

  /**
   * Structured semantic search for the AI Gallery screen: embeds [query] and returns the closest
   * indexed items (optionally filtered by exact [tag]).
   */
  suspend fun searchItems(
    context: Context,
    query: String,
    topK: Int = 60,
    tag: String = "",
  ): SearchOutcome =
    withContext(Dispatchers.IO) {
      if (query.isBlank()) {
        val page = galleryPage(context, tag, topK.coerceIn(1, 200), 0)
        return@withContext SearchOutcome(null, page.items)
      }
      val emb =
        embedder(context)
          ?: return@withContext SearchOutcome("EmbeddingGemma model is not downloaded", emptyList())
      val queryEmbedding =
        emb.generateTextEmbedding(query)
          ?: return@withContext SearchOutcome("could not embed the query text", emptyList())
      val items = RagStore(context).all()
      val scored =
        items
          .filter { item -> tag.isBlank() || item.tags.any { it.equals(tag, ignoreCase = true) } }
          .map { item -> ScoredItem(item, cosine(queryEmbedding, item.embedding)) }
          .sortedByDescending { it.score ?: 0.0 }
          .take(topK.coerceIn(1, 200))
      SearchOutcome(null, scored)
    }

  /** Structured listing of indexed items (optionally by tag), including embeddings. */
  fun listItems(context: Context, tag: String = "", limit: Int = 200): List<ScoredItem> =
    RagStore(context)
      .all()
      .filter { item -> tag.isBlank() || item.tags.any { it.equals(tag, ignoreCase = true) } }
      .take(limit.coerceIn(1, 500))
      .map { ScoredItem(it, null) }

  /** All distinct tags currently stored in the index (for the AI Gallery filter chips). */
  fun allTags(context: Context): List<String> = RagStore(context).allTags()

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

  /**
   * Marks an indexed item as favorite in MediaStore (`IS_FAVORITE`) so the stock OEM gallery shows
   * it in its "Favorites" album. Tries a direct update first; if the app does not own the file (or
   * lacks extra access) falls back to the system `createFavoriteRequest` consent dialog.
   */
  fun setFavorite(context: Context, id: String, favorite: Boolean): String {
    val item = RagStore(context).get(id) ?: return "failed: no indexed media with id '$id'"
    val uri = Uri.parse(item.uri)
    val resolver = context.contentResolver
    val values =
      ContentValues().apply {
        put(MediaStore.MediaColumns.IS_FAVORITE, if (favorite) 1 else 0)
      }
    try {
      val updated = resolver.update(uri, values, null, null)
      if (updated > 0) {
        return "succeeded: $id favorite=$favorite"
      }
    } catch (e: Exception) {
      Log.w(TAG, "direct favorite update failed: ${e.message}")
    }
    return try {
      val pi = MediaStore.createFavoriteRequest(resolver, listOf(uri), favorite)
      context.startIntentSender(
        pi.intentSender,
        Intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        0,
        0,
        0,
      )
      "succeeded: requested favorite=$favorite for $id (confirm the system dialog in the gallery/OS)"
    } catch (e: Exception) {
      "failed: could not set favorite: ${e.message}"
    }
  }

  /**
   * Copies an indexed photo into a user-visible album folder (`DCIM/MyAlbums/AI Agent - <album>/`)
   * via MediaStore, so the stock OEM gallery shows a separate album with the agent's tagged items
   * (ColorOS lists user albums from DCIM/MyAlbums). Videos are not copied.
   */
  fun addToAlbum(context: Context, id: String, album: String): String {
    val clean = album.trim().replace(Regex("[^A-Za-z0-9А-Яа-яЁё _-]"), "_").take(48)
    if (clean.isEmpty()) return "failed: album name is empty"
    val item = RagStore(context).get(id) ?: return "failed: no indexed media with id '$id'"
    if (item.kind != "image") return "failed: album copy supports photos only ($id is ${item.kind})"
    val resolver = context.contentResolver
    // ColorOS Gallery lists user albums from DCIM/MyAlbums/<name>/ (and DCIM/<name>/), while
    // Pictures/<name>/ folders are not shown as albums — verified on the phone.
    val relativePath = "DCIM/MyAlbums/AI Agent - $clean/"
    val values =
      ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, item.title)
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
      }
    return try {
      val outUri =
        resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
          ?: return "failed: MediaStore insert failed"
      resolver.openInputStream(Uri.parse(item.uri))?.use { input ->
        resolver.openOutputStream(outUri)?.use { output -> input.copyTo(output) }
      } ?: return "failed: could not read source image"
      values.clear()
      values.put(MediaStore.MediaColumns.IS_PENDING, 0)
      resolver.update(outUri, values, null, null)
      "succeeded: copied $id into album 'AI Agent - $clean' ($relativePath)"
    } catch (e: Exception) {
      Log.w(TAG, "album copy failed", e)
      "failed: album copy failed: ${e.message}"
    }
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

  internal fun queryMedia(context: Context, filter: MediaFilter): List<MediaEntry> {
    val out = ArrayList<MediaEntry>()
    val collections =
      if (filter.videos) {
        listOf(
          "img" to MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
          "vid" to MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        )
      } else {
        listOf("img" to MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
      }
    val projection =
      arrayOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.DATE_MODIFIED,
        "bucket_display_name",
        "relative_path",
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.WIDTH,
        MediaStore.MediaColumns.HEIGHT,
      )
    // No SQL LIMIT in sortOrder: some MediaStore implementations (ColorOS) reject it.
    val sort = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
    for ((prefix, collection) in collections) {
      try {
        context.contentResolver.query(collection, projection, null, null, sort)?.use { c ->
          val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
          val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
          val dateIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
          val bucketIdx = c.getColumnIndex("bucket_display_name")
          val pathIdx = c.getColumnIndex("relative_path")
          val sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
          val widthIdx = c.getColumnIndex(MediaStore.MediaColumns.WIDTH)
          val heightIdx = c.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
          while (c.moveToNext()) {
            val mediaId = c.getLong(idIdx)
            val dateMs = c.getLong(dateIdx) * 1000L
            val bucket = if (bucketIdx >= 0) c.getString(bucketIdx).orEmpty() else ""
            val relativePath = if (pathIdx >= 0) c.getString(pathIdx).orEmpty() else ""
            if (filter.folder.isNotBlank() &&
              !bucket.contains(filter.folder, ignoreCase = true) &&
              !relativePath.contains(filter.folder, ignoreCase = true)
            ) {
              continue
            }
            if (filter.dateFromMs > 0 && dateMs < filter.dateFromMs) continue
            if (filter.dateToMs > 0 && dateMs > filter.dateToMs) continue
            out.add(
              MediaEntry(
                id = "${prefix}_$mediaId",
                uri = ContentUris.withAppendedId(collection, mediaId),
                kind = if (prefix == "vid") "video" else "image",
                title = c.getString(nameIdx) ?: "${prefix}_$mediaId",
                dateMs = dateMs,
                bucket = bucket,
                relativePath = relativePath,
                sizeBytes = if (sizeIdx >= 0) c.getLong(sizeIdx) else 0L,
                width = if (widthIdx >= 0) c.getInt(widthIdx) else 0,
                height = if (heightIdx >= 0) c.getInt(heightIdx) else 0,
              )
            )
          }
        }
      } catch (e: Exception) {
        Log.w(TAG, "media query failed ($prefix): ${e.message}")
      }
    }
    return out.sortedByDescending { it.dateMs }
  }

  /**
   * Fast content hash for duplicate detection: SHA-256 over size + first 128 KB + last 128 KB
   * (whole content for small files). Exact copies (same bytes) always hash equal without reading
   * the full file again, so duplicates never reach the embedding model.
   */
  internal fun contentHash(context: Context, uri: Uri, sizeBytes: Long): String? =
    try {
      context.contentResolver.openInputStream(uri)?.use { input ->
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        digest.update(sizeBytes.toString().toByteArray())
        val head = ByteArray(HASH_CHUNK_BYTES)
        var read = 0
        while (read < head.size) {
          val n = input.read(head, read, head.size - read)
          if (n < 0) break
          read += n
        }
        if (read > 0) digest.update(head, 0, read)
        if (sizeBytes > read + HASH_CHUNK_BYTES.toLong()) {
          skipFully(input, sizeBytes - read - HASH_CHUNK_BYTES)
          val tail = ByteArray(HASH_CHUNK_BYTES)
          var tr = 0
          while (tr < tail.size) {
            val n = input.read(tail, tr, tail.size - tr)
            if (n < 0) break
            tr += n
          }
          if (tr > 0) digest.update(tail, 0, tr)
        } else {
          val buf = ByteArray(64 * 1024)
          while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            digest.update(buf, 0, n)
          }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
      }
    } catch (e: Exception) {
      Log.w(TAG, "content hash failed for $uri: ${e.message}")
      null
    }

  private fun skipFully(input: java.io.InputStream, count: Long) {
    var left = count
    while (left > 0) {
      val skipped = input.skip(left)
      if (skipped <= 0) {
        if (input.read() < 0) return
        left--
      } else {
        left -= skipped
      }
    }
  }

  private const val HASH_CHUNK_BYTES = 128 * 1024

  internal fun loadJpegBytes(context: Context, uri: Uri): ByteArray? {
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

/**
 * Background media indexing job for large libraries (e.g. 10k photos): runs continuously in the
 * process (kept alive by [AgentBackground] foreground service) at background thread priority with
 * adaptive pauses, indexing unindexed/changed photos and videos until done. Progress is exposed
 * via [status] (also used by the `media_index_status` intent). Resumable: restarting skips what is
 * already in `media_rag.db`.
 */
object MediaIndexJob {
  data class Progress(
    val running: Boolean = false,
    val total: Int = 0,
    val indexed: Int = 0,
    val failed: Int = 0,
    val remaining: Int = 0,
    val duplicates: Int = 0,
    val startedAtMs: Long = 0L,
    val lastError: String = "",
  )

  private val lock = Any()
  @Volatile private var progress = Progress()
  private var job: kotlinx.coroutines.Job? = null
  private val scope = kotlinx.coroutines.CoroutineScope(
    kotlinx.coroutines.SupervisorJob() + Dispatchers.IO
  )
  private const val TAG = "AGMediaIndexJob"

  fun status(): String {
    val p = synchronized(lock) { progress }
    if (p.total == 0 && !p.running) return "indexing job has not been started"
    val elapsedSec = if (p.startedAtMs > 0) (System.currentTimeMillis() - p.startedAtMs) / 1000 else 0
    return "running=${p.running} total=${p.total} indexed=${p.indexed} failed=${p.failed} " +
      "duplicates=${p.duplicates} remaining=${p.remaining} elapsed=${elapsedSec}s" +
      (if (p.lastError.isNotEmpty()) " error=\"${p.lastError}\"" else "")
  }

  /** Starts (or reports already running) background indexing of all unindexed media. */
  fun start(context: Context, filter: MediaRagService.MediaFilter): String {
    val appContext = context.applicationContext
    synchronized(lock) {
      if (progress.running) return "already running: " + status()
    }
    val emb = MediaRagService.embedder(appContext)
      ?: return "failed: EmbeddingGemma model is not downloaded"
    val allEntries = MediaRagService.queryMedia(appContext, filter)
    if (allEntries.isEmpty()) return "succeeded: no media found (grant photo/video access first)"
    val store = RagStore(appContext)
    val indexedItems = store.all()
    val known = indexedItems.associate { it.id to it.dateMs }
    // Backfill content hashes for items indexed before dedup existed (one-time, cheap: size +
    // head/tail 128 KB per file), so duplicates are known without re-embedding anything.
    for (item in indexedItems) {
      if (item.contentHash.isNotEmpty()) continue
      val uri = runCatching { Uri.parse(item.uri) }.getOrNull() ?: continue
      val size =
        runCatching { appContext.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }
          .getOrNull() ?: 0L
      val hash = MediaRagService.contentHash(appContext, uri, size) ?: continue
      store.updateHash(item.id, hash, size)
    }
    val hashOwner = store.all()
      .filter { it.contentHash.isNotEmpty() }
      .associate { it.contentHash to it.id }
      .toMutableMap()
    val candidates = allEntries.filter { filter.force || known[it.id] != it.dateMs }
    if (candidates.isEmpty()) {
      return "succeeded: all ${allEntries.size} media items are already indexed (total=${store.count()})"
    }
    synchronized(lock) {
      progress = Progress(
        running = true,
        total = candidates.size,
        remaining = candidates.size,
        startedAtMs = System.currentTimeMillis(),
      )
    }
    AgentBackground.start(appContext, "media-index-job", "Индексация медиа…")
    job = scope.launch {
      val oldPriority = Process.getThreadPriority(Process.myTid())
      Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
      try {
        var indexed = 0
        var failed = 0
        var duplicates = 0
        var remaining = candidates.size
        for (entry in candidates) {
          if (!isActive) break
          val hash = MediaRagService.contentHash(appContext, entry.uri, entry.sizeBytes)
          val owner = if (hash != null) hashOwner[hash] else null
          if (hash != null && owner != null && owner != entry.id) {
            // Same content as an already indexed item: do not embed or index the duplicate.
            duplicates++
          } else {
            try {
              val bytes = MediaRagService.loadJpegBytes(appContext, entry.uri)
              val embedding = if (bytes != null) emb.generateImageEmbedding(bytes) else null
              if (embedding == null || embedding.isEmpty()) {
                failed++
              } else {
                val existing = store.get(entry.id)
                val pending =
                  store.findPendingMeta(hash.orEmpty(), entry.title, entry.sizeBytes)
                store.upsert(
                  RagItem(
                    id = entry.id,
                    uri = entry.uri.toString(),
                    kind = entry.kind,
                    title = entry.title,
                    dateMs = entry.dateMs,
                    description =
                      existing?.description?.takeIf { it.isNotBlank() }.orEmpty().ifBlank {
                        pending?.description.orEmpty()
                      },
                    tags = MetadataBackup.mergeTags(existing?.tags.orEmpty(), pending?.tags.orEmpty()),
                    embedding = embedding,
                    updatedMs = System.currentTimeMillis(),
                    contentHash = hash.orEmpty(),
                    sizeBytes = entry.sizeBytes,
                    width = entry.width,
                    height = entry.height,
                    bucket = entry.bucket,
                  )
                )
                if (pending != null) store.deletePendingMeta(pending.mapKey)
                if (hash != null) hashOwner[hash] = entry.id
                indexed++
              }
            } catch (e: Exception) {
              Log.w(TAG, "background indexing ${entry.id} failed", e)
              failed++
            }
          }
          remaining--
          synchronized(lock) {
            progress = progress.copy(
              running = true,
              indexed = indexed,
              failed = failed,
              duplicates = duplicates,
              remaining = remaining,
            )
          }
          delay(MediaRagService.idlePauseMs(appContext, MediaRagService.deviceThrottled(appContext)))
        }
        synchronized(lock) { progress = progress.copy(running = false, remaining = remaining) }
      } catch (e: kotlinx.coroutines.CancellationException) {
        synchronized(lock) { progress = progress.copy(running = false, lastError = "cancelled") }
      } finally {
        Process.setThreadPriority(oldPriority)
        AgentBackground.stop(appContext, "media-index-job")
      }
    }
    val filterNote =
      listOfNotNull(
        filter.folder.takeIf { it.isNotBlank() }?.let { "folder=$it" },
        filter.dateFromMs.takeIf { it > 0 }?.let { "from=$it" },
        filter.dateToMs.takeIf { it > 0 }?.let { "to=$it" },
        "videos=${filter.videos}",
      ).joinToString(", ")
    return "succeeded: started background indexing of ${candidates.size} items " +
      "(total matched=${allEntries.size}; $filterNote); poll with media_index_status, stop with media_index_stop"
  }

  /** Cancels the running background job. */
  fun stop(context: Context): String {
    val running = synchronized(lock) { progress.running }
    job?.cancel()
    job = null
    synchronized(lock) { progress = progress.copy(running = false, lastError = "stopped") }
    AgentBackground.stop(context.applicationContext, "media-index-job")
    return if (running) "succeeded: indexing job stopped" else "no indexing job running"
  }

}
