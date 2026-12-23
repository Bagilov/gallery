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
import android.provider.MediaStore
import com.google.ai.edge.gallery.intents.SharedStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * User-facing facade of the text/notes/scans RAG for the smart file search screen: source stats,
 * semantic search returning structured hits, recent-document browsing and full-text lookup.
 */
object TextSearchApi {
  /** Counts used by the user-facing smart search screen. */
  data class Stats(
    val allFilesAccess: Boolean = false,
    val embedderReady: Boolean = false,
    val ocrReady: Boolean = false,
    val textFiles: Int = 0,
    val pdfs: Int = 0,
    val images: Int = 0,
    val notes: Int = 0,
    val docs: Int = 0,
    val chunks: Int = 0,
  )

  /** One document match for the user-facing search screen. */
  data class SearchItem(
    val id: String,
    val kind: String,
    val title: String,
    val source: String,
    val uri: String,
    val score: Double,
    val snippet: String,
    val tags: List<String>,
    val path: String = "",
  )

  data class SearchOutcome(
    val items: List<SearchItem>,
    val error: String? = null,
    val scored: Boolean = true,
  )

    /** Source/index counts for the smart search screen (scans are not OCRed here). */
  suspend fun stats(context: Context): Stats {
    val files = withContext(Dispatchers.IO) { TextRagSources.scan(context, TextRagSources.Filter()) }
    val store = TextRagStore(context)
    val docs = withContext(Dispatchers.IO) { store.allDocs() }
    val pdfs = files.count { it.kind == TextRagFiles.KIND_SCAN && TextRagFiles.isPdfFile(it.title) }
    return Stats(
      allFilesAccess = SharedStorage.isGranted(),
      embedderReady = withContext(Dispatchers.IO) { TextRagService.embedder(context) != null },
      ocrReady = TextOcr.isSupported(context),
      textFiles = files.count { it.kind == TextRagFiles.KIND_TEXT },
      pdfs = pdfs,
      images = files.count { it.kind == TextRagFiles.KIND_SCAN } - pdfs,
      notes = docs.count { it.kind == TextRagFiles.KIND_NOTE },
      docs = docs.size,
      chunks = withContext(Dispatchers.IO) { store.countChunks() },
    )
  }

  /** Semantic search for the UI; a blank query lists the most recent indexed documents. */
  suspend fun searchItems(
    context: Context,
    query: String,
    limit: Int = 60,
    kind: String = "",
    tag: String = "",
  ): SearchOutcome {
    val q = query.trim()
    if (q.isEmpty()) return SearchOutcome(browseItems(context, kind, tag, limit), scored = false)
    val emb = TextRagService.embedder(context) ?: return SearchOutcome(emptyList(), "EmbeddingGemma-2 is not downloaded")
    val vector =
      withContext(Dispatchers.IO) { runCatching { emb.generateTextEmbedding(q) }.getOrNull() }
        ?: return SearchOutcome(emptyList(), "Could not embed the query")
    val store = TextRagStore(context)
    val (docs, chunks) = withContext(Dispatchers.IO) { store.allDocs() to store.allChunks() }
    if (docs.isEmpty() || chunks.isEmpty()) {
      return SearchOutcome(emptyList(), "Nothing indexed yet")
    }
    val docById = docs.associateBy { it.id }
    val scored =
      chunks.mapNotNull { chunk ->
        val doc = docById[chunk.docId] ?: return@mapNotNull null
        if (!matchesKind(doc, kind)) return@mapNotNull null
        if (!matchesTag(doc, tag)) return@mapNotNull null
        ScoredChunk(chunk, doc, TextRagFiles.cosine(vector, chunk.embedding))
      }
    val hits = TextRagFiles.selectTopHits(scored, limit.coerceIn(1, 100))
    val items =
      withContext(Dispatchers.IO) {
        hits.map { hit ->
          SearchItem(
            id = hit.doc.id,
            kind = hit.doc.kind,
            title = hit.doc.title,
            source = hit.doc.source,
            uri = hit.doc.uri,
            score = hit.score,
            snippet = TextRagFiles.snippet(hit.chunk.text, 320),
            tags = hit.doc.tags,
            path = displayPath(context, hit.doc.uri),
          )
        }
      }
    return SearchOutcome(items)
  }

  /** Indexed documents without a query, newest or most recently updated first. */
  fun browseItems(context: Context, kind: String, tag: String, limit: Int): List<SearchItem> {
    val docs = TextRagStore(context).allDocs()
    return docs
      .filter { matchesKind(it, kind) && matchesTag(it, tag) && it.text.isNotBlank() }
      .sortedByDescending { maxOf(it.dateMs, it.updatedMs) }
      .take(limit.coerceIn(1, 200))
      .map { doc ->
        SearchItem(
          id = doc.id,
          kind = doc.kind,
          title = doc.title,
          source = doc.source,
          uri = doc.uri,
          score = 0.0,
          snippet = TextRagFiles.snippet(doc.text, 240),
          tags = doc.tags,
          path = displayPath(context, doc.uri),
        )
      }
  }

  /** Human-readable full path: file path, MediaStore file path, or `note:<id>` for notes. */
  fun displayPath(context: Context, uri: String): String {
    if (!uri.startsWith("content://")) return uri
    return try {
      context.contentResolver
        .query(Uri.parse(uri), arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        ?.takeIf { it.isNotBlank() }
        ?: uri
    } catch (e: Exception) {
      uri
    }
  }

  fun document(context: Context, id: String): TextDoc? = TextRagStore(context).getDoc(id.trim())

  private fun matchesKind(doc: TextDoc, kind: String): Boolean =
    kind.isBlank() || doc.kind.equals(kind.trim(), ignoreCase = true)

  private fun matchesTag(doc: TextDoc, tag: String): Boolean =
    tag.isBlank() || doc.tags.any { it.equals(tag.trim(), ignoreCase = true) }

}
