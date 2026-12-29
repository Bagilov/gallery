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

package com.google.ai.edge.gallery.ui.aigallery

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.services.rag.MediaIndexJob
import com.google.ai.edge.gallery.services.rag.MediaRagService
import com.google.ai.edge.gallery.services.rag.MetadataBackup
import com.google.ai.edge.gallery.services.rag.RagItem
import com.google.ai.edge.gallery.services.textrag.TextIndexJob
import com.google.ai.edge.gallery.services.textrag.TextMediaOcrJob
import com.google.ai.edge.gallery.services.textrag.TextMediaDetector
import com.google.ai.edge.gallery.ui.filesearch.MediaTextCandidatesDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val GALLERY_PAGE_SIZE = 60
private const val GALLERY_MAX_ITEMS = 500
private const val GALLERY_SEARCH_LIMIT = 60
private const val GALLERY_SEARCH_CANDIDATES = 200
private const val GALLERY_MIN_SCORE_DEFAULT = 0.55f
private const val GALLERY_MIN_SCORE_RANGE_START = 0.40f
private const val GALLERY_MIN_SCORE_RANGE_END = 0.80f

/**
 * AI Gallery: search the agent's media index by natural language (EmbeddingGemma text→image
 * embeddings) and filter by agent-assigned tags. Files/folders are never modified — tags and
 * embeddings live in `media_rag.db`. Indexing is incremental in a background job.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiGalleryScreen(
  navigateUp: () -> Unit,
  onOpenDuplicates: () -> Unit = {},
  onOpenPeople: () -> Unit = {},
) {
  val context = LocalContext.current
  val resources = context.resources
  val scope = rememberCoroutineScope()
  val extractStartedMessage = stringResource(R.string.ai_gallery_extract_started)
  var hasPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) ==
        PackageManager.PERMISSION_GRANTED
    )
  }
  val permissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      hasPermission = granted
    }
  LaunchedEffect(Unit) {
    if (!hasPermission) permissionLauncher.launch(Manifest.permission.READ_MEDIA_IMAGES)
  }

  var query by remember { mutableStateOf("") }
  var lastQuery by remember { mutableStateOf("") }
  var selectedTag by remember { mutableStateOf("") }
  var tags by remember { mutableStateOf(listOf<String>()) }
  var results by remember { mutableStateOf(listOf<MediaRagService.ScoredItem>()) }
  var scoredAll by remember { mutableStateOf(listOf<MediaRagService.ScoredItem>()) }
  var minScore by remember { mutableStateOf(GALLERY_MIN_SCORE_DEFAULT) }
  var searchOptionsExpanded by remember { mutableStateOf(true) }
  var loading by remember { mutableStateOf(true) }
  var paging by remember { mutableStateOf(false) }
  var searchError by remember { mutableStateOf<String?>(null) }
  var indexingStatus by remember { mutableStateOf(MediaIndexJob.status()) }
  var indexRunning by remember { mutableStateOf(false) }
  var detail by remember { mutableStateOf<RagItem?>(null) }
  var menuOpen by remember { mutableStateOf(false) }
  var textCandidates by remember { mutableStateOf(listOf<TextMediaDetector.Candidate>()) }
  var showTextCandidates by remember { mutableStateOf(false) }
  var loadJob by remember { mutableStateOf<Job?>(null) }
  val loadToken = remember { intArrayOf(0) }

  fun refreshTags() {
    scope.launch {
      val fresh = withContext(Dispatchers.IO) { MediaRagService.allTags(context) }
      if (fresh.isNotEmpty()) tags = fresh
    }
  }

  fun applyThreshold() {
    results = MediaRagService.filterByScore(scoredAll, minScore.toDouble(), GALLERY_SEARCH_LIMIT)
  }

  fun reload() {
    loadJob?.cancel()
    val token = ++loadToken[0]
    val text = query.trim()
    val tag = selectedTag
    loadJob =
      scope.launch {
        loading = true
        paging = false
        searchError = null
        lastQuery = text
        if (text.isEmpty()) {
          scoredAll = emptyList()
          val first = MediaRagService.galleryPage(context, tag, GALLERY_PAGE_SIZE, 0)
          if (loadToken[0] != token) return@launch
          results = first.items
          loading = false
          refreshTags()
          var offset = first.items.size
          var hasMore = first.hasMore
          while (hasMore && offset < GALLERY_MAX_ITEMS) {
            paging = true
            val next = MediaRagService.galleryPage(context, tag, GALLERY_PAGE_SIZE, offset)
            if (loadToken[0] != token) return@launch
            if (next.items.isEmpty()) break
            results = results + next.items
            offset += next.items.size
            hasMore = next.hasMore
          }
          paging = false
        } else {
          val outcome =
            withContext(Dispatchers.IO) {
              MediaRagService.searchItems(context, text, GALLERY_SEARCH_CANDIDATES, tag)
            }
          if (loadToken[0] != token) return@launch
          scoredAll = outcome.items
          applyThreshold()
          searchError = outcome.error
          loading = false
          refreshTags()
        }
      }
  }
  LaunchedEffect(hasPermission) {
    if (hasPermission) {
      reload()
    } else {
      loading = false
    }
  }
  val backupExportLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
      uri ->
      if (uri != null) {
        scope.launch {
          val message =
            runCatching { MetadataBackup.exportTo(context, uri) }
              .fold(
                onSuccess = { count ->
                  resources.getString(R.string.ai_gallery_backup_exported, count)
                },
                onFailure = { error ->
                  resources.getString(
                    R.string.ai_gallery_backup_failed,
                    error.message ?: error.javaClass.simpleName,
                  )
                },
              )
          Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
      }
    }
  val backupImportLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) {
        scope.launch {
          val message =
            runCatching { MetadataBackup.restoreFrom(context, uri) }
              .fold(
                onSuccess = { result ->
                  resources.getString(
                    R.string.ai_gallery_backup_restored,
                    result.matched,
                    result.pending,
                    result.skipped,
                    result.peopleMatched,
                    result.peoplePending,
                  )
                },
                onFailure = { error ->
                  resources.getString(
                    R.string.ai_gallery_backup_failed,
                    error.message ?: error.javaClass.simpleName,
                  )
                },
              )
          Toast.makeText(context, message, Toast.LENGTH_LONG).show()
          reload()
        }
      }
    }
  LaunchedEffect(indexRunning) {
    if (!indexRunning) return@LaunchedEffect
    while (true) {
      delay(1000)
      indexingStatus = MediaIndexJob.status()
      if (!indexingStatus.contains("running=true")) break
    }
    indexRunning = false
    reload()
    scope.launch { textCandidates = TextMediaDetector.refresh(context, force = true) }
  }

  Scaffold(
    topBar = {
      CenterAlignedTopAppBar(
        title = { Text(stringResource(R.string.ai_gallery_title)) },
        navigationIcon = {
          IconButton(onClick = navigateUp) {
            Icon(
              Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = stringResource(R.string.close),
            )
          }
        },
        actions = {
          Box {
            IconButton(
              onClick = {
                menuOpen = true
                scope.launch { textCandidates = TextMediaDetector.refresh(context) }
              }
            ) {
              Icon(
                Icons.Rounded.MoreVert,
                contentDescription = stringResource(R.string.dupes_more_options),
              )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
              DropdownMenuItem(
                text = { Text(stringResource(R.string.dupes_open)) },
                onClick = {
                  menuOpen = false
                  onOpenDuplicates()
                },
              )
              DropdownMenuItem(
                text = { Text(stringResource(R.string.people_title)) },
                onClick = {
                  menuOpen = false
                  onOpenPeople()
                },
              )
              DropdownMenuItem(
                text = {
                  Text(
                    stringResource(
                      if (indexRunning) R.string.ai_gallery_indexing else R.string.ai_gallery_index
                    )
                  )
                },
                enabled = !indexRunning,
                onClick = {
                  menuOpen = false
                  scope.launch {
                    withContext(Dispatchers.IO) {
                      MediaIndexJob.start(context, MediaRagService.MediaFilter(videos = true))
                    }
                    indexingStatus = MediaIndexJob.status()
                    indexRunning = true
                  }
                },
              )
              DropdownMenuItem(
                text = { Text(stringResource(R.string.ai_gallery_extract_photos, textCandidates.size)) },
                enabled = textCandidates.isNotEmpty(),
                onClick = {
                  menuOpen = false
                  showTextCandidates = true
                },
              )
              DropdownMenuItem(
                text = { Text(stringResource(R.string.ai_gallery_backup_export)) },
                onClick = {
                  menuOpen = false
                  val day =
                    java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
                      .format(java.util.Date())
                  backupExportLauncher.launch("ai-agent-metadata-$day.json")
                },
              )
              DropdownMenuItem(
                text = { Text(stringResource(R.string.ai_gallery_backup_import)) },
                onClick = {
                  menuOpen = false
                  backupImportLauncher.launch(
                    arrayOf("application/json", "text/plain", "application/octet-stream")
                  )
                },
              )
            }
          }
        },
      )
    },
  ) { innerPadding ->
    Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedTextField(
          value = query,
          onValueChange = { query = it },
          modifier = Modifier.weight(1f),
          placeholder = { Text(stringResource(R.string.ai_gallery_search_hint)) },
          singleLine = true,
        )
        TextButton(
          onClick = { reload() },
          enabled = !loading && hasPermission,
        ) {
          Text(stringResource(R.string.ai_gallery_search))
        }
      }
      if (lastQuery.isNotEmpty()) {
        Row(
          modifier =
            Modifier.fillMaxWidth()
              .clickable { searchOptionsExpanded = !searchOptionsExpanded }
              .padding(horizontal = 16.dp, vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            stringResource(R.string.ai_gallery_threshold, minScore),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
          )
          Icon(
            if (searchOptionsExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = stringResource(R.string.ai_gallery_controls_toggle),
            modifier = Modifier.size(20.dp),
          )
        }
        AnimatedVisibility(
          visible = searchOptionsExpanded,
          enter = expandVertically(),
          exit = shrinkVertically(),
        ) {
          Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Slider(
              value = minScore,
              onValueChange = {
                minScore = (it * 100).toInt() / 100f
                applyThreshold()
              },
              valueRange = GALLERY_MIN_SCORE_RANGE_START..GALLERY_MIN_SCORE_RANGE_END,
            )
            Text(
              stringResource(
                R.string.ai_gallery_threshold_hint,
                results.size,
                scoredAll.size,
                minScore,
              ),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(bottom = 4.dp),
            )
          }
        }
      }
      if (tags.isNotEmpty()) {
        LazyRow(
          contentPadding = PaddingValues(horizontal = 16.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          item {
            FilterChip(
              selected = selectedTag.isEmpty(),
              onClick = { selectedTag = ""; reload() },
              label = { Text(stringResource(R.string.ai_gallery_all)) },
            )
          }
          items(tags) { tag ->
            FilterChip(
              selected = selectedTag == tag,
              onClick = { selectedTag = if (selectedTag == tag) "" else tag; reload() },
              label = { Text(tag) },
            )
          }
        }
      }
      if (indexRunning) {
        Text(
          indexingStatus,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
      }
      if (searchError != null) {
        Text(
          stringResource(R.string.ai_gallery_error, searchError ?: ""),
          color = MaterialTheme.colorScheme.error,
          style = MaterialTheme.typography.bodySmall,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
      }
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
          loading ->
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              CircularProgressIndicator()
              Text(
                stringResource(R.string.ai_gallery_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          results.isEmpty() -> {
            val message =
              if (lastQuery.isNotEmpty() && scoredAll.isNotEmpty()) {
                stringResource(R.string.ai_gallery_below_threshold, minScore)
              } else {
                stringResource(R.string.ai_gallery_empty)
              }
            Text(
              message,
              style = MaterialTheme.typography.bodyLarge,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(16.dp),
            )
          }
          else -> LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            contentPadding = PaddingValues(8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxSize(),
          ) {
            items(results, key = { it.item.id }) { scored ->
              ThumbnailCell(
                item = scored.item,
                onClick = { detail = scored.item },
              )
            }
            if (paging) {
              item(span = { GridItemSpan(maxLineSpan) }) {
                Box(
                  modifier = Modifier.fillMaxWidth().padding(12.dp),
                  contentAlignment = Alignment.Center,
                ) {
                  CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                }
              }
            }
          }
        }
      }
    }
  }

  detail?.let { item ->
    AlertDialog(
      onDismissRequest = { detail = null },
      title = { Text(item.title, style = MaterialTheme.typography.titleSmall) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Thumbnail(
            uri = item.uri,
            modifier = Modifier.fillMaxWidth().aspectRatio(1.5f),
          )
          if (item.tags.isNotEmpty()) {
            Text(
              stringResource(R.string.ai_gallery_tags, item.tags.joinToString(", ")),
              style = MaterialTheme.typography.bodyMedium,
            )
          }
          if (item.description.isNotBlank()) {
            Text(item.description, style = MaterialTheme.typography.bodySmall)
          }
          Text(
            "${item.id} · ${item.kind}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          if (item.kind == "image") {
            TextButton(
              onClick = {
                detail = null
                scope.launch {
                  val outcome = TextMediaOcrJob.start(context, listOf(item.id))
                  val message =
                    if (outcome.startsWith("succeeded")) {
                      extractStartedMessage
                    } else {
                      outcome
                    }
                  Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                  textCandidates = TextMediaDetector.refresh(context, force = true)
                }
              }
            ) {
              Text(stringResource(R.string.ai_gallery_extract_text))
            }
          }
        }
      },
      confirmButton = {
        TextButton(
          onClick = {
            runCatching {
              val mime = if (item.kind == "video") "video/*" else "image/*"
              context.startActivity(
                Intent(Intent.ACTION_VIEW)
                  .setDataAndType(Uri.parse(item.uri), mime)
                  .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
              )
            }
            detail = null
          }
        ) {
          Text(stringResource(R.string.ai_gallery_open_in_gallery))
        }
      },
      dismissButton = {
        TextButton(onClick = { detail = null }) { Text(stringResource(R.string.close)) }
      },
    )
  }

  if (showTextCandidates && textCandidates.isNotEmpty()) {
    MediaTextCandidatesDialog(
      candidates = textCandidates,
      onClose = { showTextCandidates = false },
      onRecognize = { ids ->
        showTextCandidates = false
        scope.launch {
          val outcome = TextMediaOcrJob.start(context, ids)
          val message =
            if (outcome.startsWith("succeeded")) {
              extractStartedMessage
            } else {
              outcome
            }
          Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
          textCandidates = TextMediaDetector.refresh(context, force = true)
        }
      },
      onDismissSelected = { ids ->
        TextMediaDetector.dismiss(context, ids)
        scope.launch { textCandidates = TextMediaDetector.refresh(context, force = true) }
      },
    )
  }
}

@Composable
private fun ThumbnailCell(item: RagItem, onClick: () -> Unit) {
  Box(modifier = Modifier.fillMaxWidth()) {
    Thumbnail(
      uri = item.uri,
      modifier = Modifier.fillMaxWidth().aspectRatio(1f).padding(0.dp),
      onClick = onClick,
    )
  }
}

@Composable
internal fun Thumbnail(
  uri: String,
  modifier: Modifier = Modifier,
  onClick: (() -> Unit)? = null,
) {
  val context = LocalContext.current
  var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
  LaunchedEffect(uri) {
    bitmap =
      withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.loadThumbnail(Uri.parse(uri), Size(400, 400), null)
          }
          .getOrNull()
      }
  }
  val bmp = bitmap
  if (bmp != null) {
    Box(modifier = modifier) {
      Image(
        bitmap = bmp.asImageBitmap(),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier =
          if (onClick != null) {
            Modifier
              .fillMaxSize()
              .clickable { onClick() }
          } else {
            Modifier.fillMaxSize()
          },
      )
    }
  } else {
    Box(
      modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
      contentAlignment = Alignment.Center,
    ) {
      Text("…", style = MaterialTheme.typography.labelSmall)
    }
  }
}
