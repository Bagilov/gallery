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
import com.google.ai.edge.gallery.intents.SharedStorage
import com.google.ai.edge.gallery.services.rag.MediaRagService
import com.google.ai.edge.gallery.services.semanticretrieval.OnDeviceEmbedder
import com.google.ai.edge.gallery.services.vectorsearch.FileChunker
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Text RAG module for the agent: documents, notes and OCR-recognized scans are chunked, embedded
 * with EmbeddingGemma-2 (CPU) and stored in [TextRagStore] (`text_rag.db`). Supports semantic
 * search over chunks, note authoring, tags and full-text retrieval.
 */
object TextRagService {
  private const val MAX_TOP_K = 20
  private const val MAX_LIST = 100
  private const val MAX_GET_CHARS = 20_000
  private val NOTE_ID_REGEX by lazy { Regex("[A-Za-z0-9_-]{1,48}") }

  internal fun embedder(context: Context): OnDeviceEmbedder? = MediaRagService.embedder(context)

  /** Overview of indexable sources and the current index for the agent. */
  suspend fun libraryInfo(context: Context): String {
    val filter = TextRagSources.Filter()
    val files = withContext(Dispatchers.IO) { TextRagSources.scan(context, filter) }
    val store = TextRagStore(context)
    val docs = withContext(Dispatchers.IO) { store.allDocs() }
    val notes = docs.count { it.kind == TextRagFiles.KIND_NOTE }
    val texts = files.count { it.kind == TextRagFiles.KIND_TEXT }
    val pdfs = files.count { it.kind == TextRagFiles.KIND_SCAN && TextRagFiles.isPdfFile(it.title) }
    val images = files.count { it.kind == TextRagFiles.KIND_SCAN } - pdfs
    val bySource =
      files.groupingBy { it.source }.eachCount().entries.sortedByDescending { it.value }
        .joinToString(", ") { "${it.key}=${it.value}" }
    val embedderReady = withContext(Dispatchers.IO) { embedder(context) != null }
    return buildString {
      append("succeeded: sources text=$texts pdf=$pdfs images=$images notes=$notes")
      append(" | indexed docs=${docs.size} chunks=${store.countChunks()}")
      append(" | all_files_access=${SharedStorage.isGranted()}")
      append(" | embedder=${if (embedderReady) "ready" else "missing (download EmbeddingGemma-2)"}")
      append(" | ocr=${if (TextOcr.isSupported(context)) "ready (rus+eng)" else "unavailable"}")
      if (bySource.isNotEmpty()) append("\nsources: $bySource")
      append("\nUse text_index {\"folder\":\"\",\"scans\":true} to index; notes are added with text_note.")
    }
  }

  /** Creates/updates/deletes a note and immediately embeds it (or queues it for text_index). */
  suspend fun saveNote(
    context: Context,
    id: String,
    title: String,
    text: String,
    tags: List<String>,
    delete: Boolean,
  ): String {
    val store = TextRagStore(context)
    val cleanId = id.trim()
    if (delete) {
      if (cleanId.isEmpty()) return "failed: note id is required for delete"
      val existing = withContext(Dispatchers.IO) { store.getDoc(cleanId) }
        ?: return "failed: no note with id '$cleanId'"
      if (existing.kind != TextRagFiles.KIND_NOTE) {
        return "failed: '$cleanId' is a ${existing.kind} document, not a note"
      }
      withContext(Dispatchers.IO) { store.deleteDoc(cleanId) }
      return "succeeded: note $cleanId deleted"
    }
    val existing = if (cleanId.isEmpty()) null else withContext(Dispatchers.IO) { store.getDoc(cleanId) }
    if (existing != null && existing.kind != TextRagFiles.KIND_NOTE) {
      return "failed: '$cleanId' is a ${existing.kind} document, not a note"
    }
    val newText = if (text.isBlank() && existing != null) existing.text else text.trim()
    if (newText.isBlank()) return "failed: note text is required"
    val newTitle = title.trim().ifEmpty { existing?.title?.takeIf { it.isNotBlank() } ?: "Note" }
    val noteId =
      existing?.id
        ?: cleanId.ifEmpty { "note_" + UUID.randomUUID().toString().take(8) }.takeIf {
          NOTE_ID_REGEX.matches(it)
        }
          ?: ("note_" + UUID.randomUUID().toString().take(8))
    val cleanTags =
      if (tags.isEmpty() && existing != null) existing.tags
      else TextRagFiles.normalizeTags(tags)
    val now = System.currentTimeMillis()
    val doc =
      TextDoc(
        id = noteId,
        uri = "note:$noteId",
        kind = TextRagFiles.KIND_NOTE,
        title = newTitle,
        source = "notes",
        dateMs = existing?.dateMs ?: now,
        text = newText.take(TextRagSources.MAX_STORED_TEXT_CHARS),
        tags = cleanTags,
        contentHash = TextRagFiles.sha256(newText),
        sizeBytes = newText.toByteArray(Charsets.UTF_8).size.toLong(),
        pageCount = 0,
        chunkCount = existing?.chunkCount ?: 0,
        updatedMs = now,
      )
    val embedded = withContext(Dispatchers.IO) { embedDoc(context, doc) }
    return when (embedded) {
      0 -> {
        withContext(Dispatchers.IO) { store.upsertDoc(doc.copy(chunkCount = 0)) }
        "succeeded: note $noteId saved (not indexed yet: EmbeddingGemma-2 is not downloaded; " +
          "download it and call text_index)"
      }
      -1 -> {
        withContext(Dispatchers.IO) { store.upsertDoc(doc.copy(chunkCount = 0)) }
        "succeeded: note $noteId saved (embedding failed; call text_index to retry)"
      }
      else -> "succeeded: note $noteId saved and indexed ($embedded chunks, title=\"$newTitle\")"
    }
  }

  /**
   * Embeds [doc] (already upserted by caller or not) and stores its chunks. Returns the number of
   * chunks stored, 0 when the embedder is missing, or -1 when every chunk failed to embed.
   */
  internal fun embedDoc(context: Context, doc: TextDoc): Int {
    val store = TextRagStore(context)
    val emb = embedder(context) ?: return 0
    val pieces = FileChunker.chunk(doc.text)
    if (pieces.isEmpty()) {
      store.upsertDoc(doc.copy(chunkCount = 0))
      return 0
    }
    val chunks = ArrayList<TextChunk>()
    for ((i, piece) in pieces.withIndex()) {
      val vector = runCatching { emb.generateTextEmbedding(piece) }.getOrNull() ?: continue
      if (vector.isEmpty()) continue
      chunks.add(
        TextChunk(id = "${doc.id}#$i", docId = doc.id, index = i, text = piece, embedding = vector)
      )
    }
    if (chunks.isEmpty()) return -1
    store.upsertDoc(doc.copy(chunkCount = chunks.size))
    store.replaceChunks(doc.id, chunks)
    return chunks.size
  }

  /** Semantic search over indexed chunks; returns the best chunk per matching document. */
  suspend fun search(
    context: Context,
    query: String,
    topK: Int = 5,
    tag: String = "",
    kind: String = "",
  ): String {
    if (query.isBlank()) return "failed: query is required"
    val emb = embedder(context) ?: return "failed: EmbeddingGemma-2 model is not downloaded"
    val queryEmbedding =
      withContext(Dispatchers.IO) { emb.generateTextEmbedding(query) }
        ?: return "failed: could not embed the query text"
    val store = TextRagStore(context)
    val (docs, chunks) = withContext(Dispatchers.IO) { store.allDocs() to store.allChunks() }
    if (docs.isEmpty() || chunks.isEmpty()) {
      return "failed: text index is empty; call text_index (files/scans) or text_note first"
    }
    val docById = docs.associateBy { it.id }
    val scored =
      chunks.mapNotNull { chunk ->
        val doc = docById[chunk.docId] ?: return@mapNotNull null
        if (kind.isNotBlank() && !doc.kind.equals(kind.trim(), ignoreCase = true)) return@mapNotNull null
        if (tag.isNotBlank() && doc.tags.none { it.equals(tag.trim(), ignoreCase = true) }) {
          return@mapNotNull null
        }
        ScoredChunk(chunk, doc, TextRagFiles.cosine(queryEmbedding, chunk.embedding))
      }
    val hits = TextRagFiles.selectTopHits(scored, topK.coerceIn(1, MAX_TOP_K))
    if (hits.isEmpty()) return "no matches (kind='$kind', tag='$tag')"
    return "succeeded (matches=${hits.size})\n" +
      hits.joinToString("\n") { hit ->
        val header =
          "- ${hit.doc.id} | ${hit.doc.kind} | \"${hit.doc.title}\" | " +
            "score=" + String.format(Locale.US, "%.3f", hit.score) +
            " | tags=[${hit.doc.tags.joinToString(", ")}] | source=${hit.doc.source}"
        "$header\n  ${TextRagFiles.snippet(hit.chunk.text)}"
      }
  }

  /** Returns the stored text of a document (note, text file or OCR result). */
  fun get(context: Context, id: String, maxChars: Int): String {
    val doc = TextRagStore(context).getDoc(id.trim())
      ?: return "failed: no indexed document with id '$id' (use text_list or text_search)"
    if (doc.text.isBlank()) {
      return "failed: ${doc.id} (\"${doc.title}\") has no stored text"
    }
    val limit = maxChars.coerceIn(200, MAX_GET_CHARS)
    val body = if (doc.text.length <= limit) doc.text else doc.text.take(limit) + "\n…(truncated)"
    val tags = if (doc.tags.isEmpty()) "[]" else "[${doc.tags.joinToString(", ")}]"
    return "succeeded: ${doc.id} | ${doc.kind} | \"${doc.title}\" | source=${doc.source} | " +
      "chunks=${doc.chunkCount} | tags=$tags\n$body"
  }

  /** Sets (replace) or appends tags on an indexed document. */
  fun tag(context: Context, id: String, tags: List<String>, append: Boolean): String {
    val store = TextRagStore(context)
    val doc = store.getDoc(id.trim())
      ?: return "failed: no indexed document with id '$id' (use text_list)"
    val clean = TextRagFiles.normalizeTags(tags)
    if (clean.isEmpty()) return "failed: tags are empty"
    val merged = if (append) (doc.tags + clean).distinct() else clean
    store.updateTags(doc.id, merged, System.currentTimeMillis())
    return "succeeded: ${doc.id} tags=[${merged.joinToString(", ")}]"
  }

  /** Lists indexed documents with their id, kind, title, tags and chunk count. */
  fun list(context: Context, tag: String, kind: String, limit: Int): String {
    val store = TextRagStore(context)
    val docs =
      store.allDocs().filter { doc ->
        (kind.isBlank() || doc.kind.equals(kind.trim(), ignoreCase = true)) &&
          (tag.isBlank() || doc.tags.any { it.equals(tag.trim(), ignoreCase = true) })
      }.take(limit.coerceIn(1, MAX_LIST))
    if (docs.isEmpty()) {
      return "no indexed documents" + (if (tag.isNotBlank()) " with tag '$tag'" else "") +
        (if (kind.isNotBlank()) " of kind '$kind'" else "")
    }
    val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    return "succeeded (total=${store.countDocs()})\n" +
      docs.joinToString("\n") { doc ->
        val tags = if (doc.tags.isEmpty()) "[]" else "[${doc.tags.joinToString(", ")}]"
        "- ${doc.id} | ${doc.kind} | \"${doc.title}\" | ${fmt.format(Date(doc.dateMs))} | " +
          "source=${doc.source} | chunks=${doc.chunkCount} | tags=$tags"
      }
  }
}
