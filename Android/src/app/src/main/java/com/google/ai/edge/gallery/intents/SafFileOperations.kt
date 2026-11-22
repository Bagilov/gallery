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

package com.google.ai.edge.gallery.intents

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import com.google.ai.edge.gallery.data.DataStoreRepository
import java.io.File

/** A user-granted Storage Access Framework directory. */
data class GrantedTree(val name: String, val uri: Uri)

/**
 * Storage Access Framework bridge for the agent: imports picked documents into the file sandbox and
 * writes/exports sandbox files into user-granted directories (persisted tree URIs).
 *
 * Grants are recorded in [DataStoreRepository] so the model can save into the same directories in
 * later sessions without re-prompting the user.
 */
object SafFileOperations {
  private const val IMPORT_DIR = "imports"
  private const val MAX_IMPORT_BYTES = 100_000_000L
  private const val DIR_MIME_TYPE = DocumentsContract.Document.MIME_TYPE_DIR

  /** Returns granted trees whose persisted URI permission is still valid. */
  fun grantedTrees(context: Context, dataStoreRepository: DataStoreRepository): List<GrantedTree> {
    val persisted =
      context.contentResolver.persistedUriPermissions
        .filter { it.isReadPermission && it.isWritePermission }
        .map { it.uri.toString() }
        .toSet()
    return dataStoreRepository.readSafTrees().entries
      .filter { it.value in persisted }
      .map { GrantedTree(name = it.key, uri = it.value.toUri()) }
      .sortedBy { it.name.lowercase() }
  }

  /** Persists the tree permission, records the grant and returns its display name. */
  fun persistTree(
    context: Context,
    dataStoreRepository: DataStoreRepository,
    treeUri: Uri,
  ): String {
    context.contentResolver.takePersistableUriPermission(
      treeUri,
      android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
    )
    val baseName = treeDisplayName(context, treeUri).ifEmpty { "Folder" }
    val existing = dataStoreRepository.readSafTrees()
    val name = uniqueName(existing.keys, baseName)
    dataStoreRepository.saveSafTree(name, treeUri.toString())
    return name
  }

  /** Removes a grant record and releases the persisted permission. */
  fun forgetTree(context: Context, dataStoreRepository: DataStoreRepository, name: String) {
    val uriString = dataStoreRepository.readSafTrees()[name] ?: return
    runCatching {
      context.contentResolver.releasePersistableUriPermission(
        uriString.toUri(),
        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
          android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
      )
    }
    dataStoreRepository.deleteSafTree(name)
  }

  /** Copies a picked document into the sandbox `imports/` folder; returns the relative path. */
  fun importDocument(context: Context, uri: Uri): String {
    val resolver = context.contentResolver
    val displayName = queryDisplayName(resolver, uri) ?: "file_${System.currentTimeMillis()}"
    querySize(resolver, uri)?.let { size ->
      if (size > MAX_IMPORT_BYTES) {
        throw IllegalStateException("File is too large to import (max 100 MB)")
      }
    }
    val safeName = displayName.replace('/', '_').replace('\\', '_').ifEmpty { "file" }
    val importsDir = File(FileSystemHandler.rootDir(context), IMPORT_DIR).apply { mkdirs() }
    val existingNames = importsDir.listFiles()?.map { it.name }?.toSet() ?: emptySet()
    val target = File(importsDir, uniqueName(existingNames, safeName))
    resolver.openInputStream(uri)?.use { input ->
      target.outputStream().use { output ->
        var copied = 0L
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
          val read = input.read(buffer)
          if (read < 0) break
          copied += read
          if (copied > MAX_IMPORT_BYTES) {
            target.delete()
            throw IllegalStateException("File is too large to import (max 100 MB)")
          }
          output.write(buffer, 0, read)
        }
      }
    } ?: throw IllegalStateException("Cannot open the picked document")
    return "$IMPORT_DIR/${target.name}"
  }

  /** Lists a directory inside a granted tree as [FileEntryDto]s (path relative to the tree). */
  fun listTree(context: Context, treeUri: Uri, relativePath: String): List<FileEntryDto> {
    val parentDocId = resolveDirectory(context, treeUri, relativePath, create = false) ?: return emptyList()
    val childrenUri =
      DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
    val entries = mutableListOf<FileEntryDto>()
    context.contentResolver
      .query(
        childrenUri,
        arrayOf(
          DocumentsContract.Document.COLUMN_DISPLAY_NAME,
          DocumentsContract.Document.COLUMN_MIME_TYPE,
          DocumentsContract.Document.COLUMN_SIZE,
        ),
        null,
        null,
        null,
      )
      ?.use { cursor ->
        while (cursor.moveToNext()) {
          val name = cursor.getString(0) ?: continue
          val mime = cursor.getString(1) ?: ""
          val isDir = mime == DIR_MIME_TYPE
          val rel = if (relativePath.isEmpty()) name else "$relativePath/$name"
          entries.add(
            FileEntryDto(
              name = name,
              path = rel,
              isDirectory = isDir,
              sizeBytes = if (isDir) 0L else cursor.getLong(2),
            )
          )
        }
      }
    return entries.sortedBy { it.name.lowercase() }
  }

  /** Writes text into a granted tree, creating parent directories and the file as needed. */
  fun writeToTree(
    context: Context,
    treeUri: Uri,
    relativePath: String,
    content: String,
    append: Boolean,
  ): String {
    val cleaned = relativePath.trim().trimStart('/')
    if (cleaned.isEmpty()) throw IllegalArgumentException("Empty file name")
    val parentPath = cleaned.substringBeforeLast('/', "")
    val fileName = cleaned.substringAfterLast('/')
    val parentDocId =
      resolveDirectory(context, treeUri, parentPath, create = true)
        ?: throw IllegalStateException("Cannot create directory: $parentPath")
    val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
    val existing = findChild(context, treeUri, parentDocId, fileName)
    val fileUri =
      existing
        ?: DocumentsContract.createDocument(
          context.contentResolver,
          parentUri,
          mimeTypeFor(fileName),
          fileName,
        )
        ?: throw IllegalStateException("Cannot create file: $fileName")
    val mode = if (append && existing != null) "wa" else "wt"
    context.contentResolver.openOutputStream(fileUri, mode)?.use { out ->
      out.write(content.toByteArray(Charsets.UTF_8))
    } ?: throw IllegalStateException("Cannot open file for writing: $fileName")
    return cleaned
  }

  /** Copies a sandbox file into a granted tree; returns the written relative path. */
  fun exportFile(context: Context, treeUri: Uri, source: File, targetName: String): String {
    val name = targetName.ifEmpty { source.name }
    val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
    val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
    val existing = findChild(context, treeUri, parentDocId, name)
    val fileUri =
      existing
        ?: DocumentsContract.createDocument(
          context.contentResolver,
          parentUri,
          mimeTypeFor(name),
          name,
        )
        ?: throw IllegalStateException("Cannot create file: $name")
    context.contentResolver.openOutputStream(fileUri, "wt")?.use { out ->
      source.inputStream().use { it.copyTo(out) }
    } ?: throw IllegalStateException("Cannot open file for writing: $name")
    return name
  }

  /** Reads a UTF-8 text file (max 1 MB) from a granted tree. */
  fun readFromTree(context: Context, treeUri: Uri, relativePath: String): String {
    val cleaned = relativePath.trim().trimStart('/')
    if (cleaned.isEmpty()) throw IllegalArgumentException("Empty file path")
    val parentPath = cleaned.substringBeforeLast('/', "")
    val fileName = cleaned.substringAfterLast('/')
    val parentDocId =
      resolveDirectory(context, treeUri, parentPath, create = false)
        ?: throw IllegalArgumentException("Directory does not exist: $parentPath")
    val fileUri =
      findChild(context, treeUri, parentDocId, fileName)
        ?: throw IllegalArgumentException("File does not exist: $cleaned")
    context.contentResolver.openInputStream(fileUri)?.use { input ->
      val bytes = input.readBytes()
      if (bytes.size > 1_000_000) {
        throw IllegalArgumentException("file too large to read (${bytes.size} bytes)")
      }
      return String(bytes, Charsets.UTF_8)
    } ?: throw IllegalStateException("Cannot open file: $cleaned")
  }

  /** A content/name search hit inside a granted tree. */
  data class TreeHit(val path: String, val line: Int, val snippet: String)

  /**
   * Searches a granted tree by file name and content. Bounded traversal (depth 6, 500 files,
   * 512 KB per file) so a huge tree cannot stall the agent.
   */
  fun searchTree(context: Context, treeUri: Uri, query: String, limit: Int): List<TreeHit> {
    if (query.isBlank()) return emptyList()
    val needle = query.lowercase()
    val hits = mutableListOf<TreeHit>()
    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
    walkTree(context, treeUri, rootDocId, "", needle, hits, limit.coerceIn(1, 50), depth = 0)
    return hits
  }

  private fun walkTree(
    context: Context,
    treeUri: Uri,
    parentDocId: String,
    prefix: String,
    needle: String,
    hits: MutableList<TreeHit>,
    limit: Int,
    depth: Int,
  ) {
    if (depth > 6 || hits.size >= limit) return
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
    var fileCount = 0
    context.contentResolver
      .query(
        childrenUri,
        arrayOf(
          DocumentsContract.Document.COLUMN_DOCUMENT_ID,
          DocumentsContract.Document.COLUMN_DISPLAY_NAME,
          DocumentsContract.Document.COLUMN_MIME_TYPE,
          DocumentsContract.Document.COLUMN_SIZE,
        ),
        null,
        null,
        null,
      )
      ?.use { cursor ->
        while (cursor.moveToNext() && hits.size < limit && fileCount < 500) {
          val docId = cursor.getString(0) ?: continue
          val name = cursor.getString(1) ?: continue
          val mime = cursor.getString(2) ?: ""
          val rel = if (prefix.isEmpty()) name else "$prefix/$name"
          if (mime == DIR_MIME_TYPE) {
            walkTree(context, treeUri, docId, rel, needle, hits, limit, depth + 1)
            continue
          }
          fileCount++
          if (name.lowercase().contains(needle)) {
            hits.add(TreeHit(rel, 0, "(file name match)"))
            continue
          }
          val size = cursor.getLong(3)
          if (size > 512_000 || !mime.startsWith("text/")) continue
          val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
          val text =
            runCatching {
                context.contentResolver.openInputStream(docUri)?.use {
                  String(it.readBytes(), Charsets.UTF_8)
                }
              }
              .getOrNull() ?: continue
          text.lineSequence().forEachIndexed { index, line ->
            if (hits.size < limit && line.lowercase().contains(needle)) {
              hits.add(TreeHit(rel, index + 1, line.trim().take(200)))
            }
          }
        }
      }
  }

  /** Best-effort display name of a tree root document. */
  fun treeDisplayName(context: Context, treeUri: Uri): String {
    val docUri =
      DocumentsContract.buildDocumentUriUsingTree(
        treeUri,
        DocumentsContract.getTreeDocumentId(treeUri),
      )
    return queryDisplayName(context.contentResolver, docUri) ?: treeUri.lastPathSegment ?: ""
  }

  private fun resolveDirectory(
    context: Context,
    treeUri: Uri,
    relativePath: String,
    create: Boolean,
  ): String? {
    var docId = DocumentsContract.getTreeDocumentId(treeUri)
    val cleaned = relativePath.trim().trimStart('/')
    if (cleaned.isEmpty()) return docId
    for (segment in cleaned.split('/')) {
      if (segment.isEmpty() || segment == ".") continue
      if (segment == "..") return null
      val child = findChild(context, treeUri, docId, segment)
      docId =
        if (child != null) {
          DocumentsContract.getDocumentId(child)
        } else if (create) {
          val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
          val created =
            DocumentsContract.createDocument(
              context.contentResolver,
              parentUri,
              DIR_MIME_TYPE,
              segment,
            ) ?: return null
          DocumentsContract.getDocumentId(created)
        } else {
          return null
        }
    }
    return docId
  }

  private fun findChild(context: Context, treeUri: Uri, parentDocId: String, name: String): Uri? {
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
    context.contentResolver
      .query(
        childrenUri,
        arrayOf(
          DocumentsContract.Document.COLUMN_DOCUMENT_ID,
          DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        ),
        null,
        null,
        null,
      )
      ?.use { cursor ->
        while (cursor.moveToNext()) {
          if (cursor.getString(1) == name) {
            return DocumentsContract.buildDocumentUriUsingTree(treeUri, cursor.getString(0))
          }
        }
      }
    return null
  }

  private fun queryDisplayName(resolver: android.content.ContentResolver, uri: Uri): String? {
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
      if (cursor.moveToFirst()) return cursor.getString(0)
    }
    return null
  }

  private fun querySize(resolver: android.content.ContentResolver, uri: Uri): Long? {
    resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
      if (cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getLong(0)
    }
    return null
  }

  private fun mimeTypeFor(fileName: String): String {
    val ext = fileName.substringAfterLast('.', "").lowercase()
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
  }

  /** Returns [base] or `base (n)` so it does not collide with [existing]. */
  internal fun uniqueName(existing: Set<String>, base: String): String {
    if (base !in existing) return base
    val dot = base.lastIndexOf('.')
    val stem = if (dot > 0) base.substring(0, dot) else base
    val ext = if (dot > 0) base.substring(dot) else ""
    var index = 1
    while ("$stem ($index)$ext" in existing) index++
    return "$stem ($index)$ext"
  }
}