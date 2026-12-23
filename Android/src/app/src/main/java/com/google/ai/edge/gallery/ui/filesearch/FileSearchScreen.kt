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

package com.google.ai.edge.gallery.ui.filesearch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.intents.AccessSettings
import com.google.ai.edge.gallery.services.textrag.TextDoc
import com.google.ai.edge.gallery.services.textrag.TextIndexJob
import com.google.ai.edge.gallery.services.textrag.TextMediaOcrJob
import com.google.ai.edge.gallery.services.textrag.TextMediaDetector
import com.google.ai.edge.gallery.services.textrag.TextRagService
import com.google.ai.edge.gallery.services.textrag.TextRagSources
import com.google.ai.edge.gallery.services.textrag.TextSearchApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Smart file search: user-facing semantic search over texts, notes and OCR-recognized scans.
 * Offers OCR for text-like photos detected in the media index; indexing runs in a background job.
 */
@Composable
fun FileSearchScreen(navigateUp: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val focusManager = LocalFocusManager.current
  val lifecycleOwner = LocalLifecycleOwner.current
  var query by remember { mutableStateOf("") }
  var kind by remember { mutableStateOf("") }
  var results by remember { mutableStateOf(listOf<TextSearchApi.SearchItem>()) }
  var searchError by remember { mutableStateOf<String?>(null) }
  var loading by remember { mutableStateOf(false) }
  var stats by remember { mutableStateOf(TextSearchApi.Stats()) }
  var job by remember { mutableStateOf(TextIndexJob.progressSnapshot()) }
  var candidates by remember { mutableStateOf(listOf<TextMediaDetector.Candidate>()) }
  var refreshTick by remember { mutableStateOf(0) }
  var detailDoc by remember { mutableStateOf<TextDoc?>(null) }
  var detailPath by remember { mutableStateOf("") }
  var showNoteDialog by remember { mutableStateOf(false) }
  var showCandidates by remember { mutableStateOf(false) }
  var notice by remember { mutableStateOf<String?>(null) }

  suspend fun refreshStats() {
    stats = TextSearchApi.stats(context)
    job = TextIndexJob.progressSnapshot()
  }

  fun reload() {
    refreshTick++
  }

  fun startIndex(filter: TextRagSources.Filter) {
    scope.launch {
      notice = null
      val outcome = TextIndexJob.start(context, filter)
      job = TextIndexJob.progressSnapshot()
      if (!outcome.startsWith("succeeded")) notice = outcome
    }
  }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) scope.launch { refreshStats() }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  LaunchedEffect(Unit) { refreshStats() }

  LaunchedEffect(refreshTick, stats.embedderReady, stats.ocrReady) {
    if (stats.embedderReady && stats.ocrReady) {
      candidates = TextMediaDetector.refresh(context, force = refreshTick > 0)
    } else {
      candidates = emptyList()
    }
  }

  LaunchedEffect(query, kind, refreshTick) {
    loading = true
    if (query.isNotBlank()) delay(350)
    val outcome = TextSearchApi.searchItems(context, query, 60, kind)
    results = outcome.items
    searchError = outcome.error
    loading = false
  }

  LaunchedEffect(job.running) {
    if (!job.running) return@LaunchedEffect
    while (true) {
      delay(700)
      val snapshot = TextIndexJob.progressSnapshot()
      job = snapshot
      if (!snapshot.running) {
        refreshStats()
        reload()
        break
      }
    }
  }

  fun openDetail(id: String) {
    scope.launch {
      val doc = withContext(Dispatchers.IO) { TextSearchApi.document(context, id) }
      if (doc != null) {
        detailDoc = doc
        detailPath = withContext(Dispatchers.IO) { TextSearchApi.displayPath(context, doc.uri) }
      }
    }
  }

  Scaffold(
    topBar = {
      FileSearchTopBar(
        jobRunning = job.running,
        onBack = navigateUp,
        onStop = {
          TextIndexJob.stop(context)
          job = TextIndexJob.progressSnapshot()
        },
        onIndex = { startIndex(it) },
        onNewNote = { showNoteDialog = true },
      )
    }
  ) { innerPadding ->
    Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
      FileSearchControls(
        query = query,
        onQueryChange = { query = it },
        onSearchSubmit = {
          focusManager.clearFocus()
          reload()
        },
        kind = kind,
        onKindChange = { kind = it },
        stats = stats,
        job = job,
        notice = notice,
        searchError = searchError,
        onIndex = { startIndex(TextRagSources.Filter(scans = true)) },
        onStop = {
          TextIndexJob.stop(context)
          job = TextIndexJob.progressSnapshot()
        },
        onGrant = { context.startActivity(AccessSettings.allFilesAccessIntent(context)) },
      )
      if (candidates.isNotEmpty() && stats.ocrReady) {
        MediaTextSuggestionCard(
          count = candidates.size,
          onReview = { showCandidates = true },
          onDismissAll = {
            TextMediaDetector.dismiss(context, candidates.map { it.mediaId })
            candidates = emptyList()
          },
        )
      }
      when {
        loading && results.isEmpty() -> {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(modifier = Modifier.size(32.dp))
          }
        }
        results.isEmpty() -> {
          Box(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            contentAlignment = Alignment.Center,
          ) {
            val text =
              if (query.isBlank()) stringResource(R.string.file_search_empty_index)
              else stringResource(R.string.file_search_no_matches)
            Text(
              text = text,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        else -> {
          LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
          ) {
            items(results, key = { it.id }) { item ->
              SearchResultCard(
                item = item,
                showScore = query.isNotBlank(),
                onClick = { openDetail(item.id) },
              )
            }
          }
        }
      }
    }
  }

  detailDoc?.let { doc ->
    FileDetailDialog(doc = doc, path = detailPath, onDismiss = { detailDoc = null })
  }

  if (showNoteDialog) {
    NewNoteDialog(
      onDismiss = { showNoteDialog = false },
      onSave = { title, text ->
        scope.launch {
          notice = TextRagService.saveNote(context, "", title, text, emptyList(), false)
          showNoteDialog = false
          refreshStats()
          reload()
        }
      },
    )
  }

  if (showCandidates && candidates.isNotEmpty()) {
    MediaTextCandidatesDialog(
      candidates = candidates,
      onClose = { showCandidates = false },
      onRecognize = { ids ->
        showCandidates = false
        scope.launch {
          notice = null
          val outcome = TextMediaOcrJob.start(context, ids)
          job = TextIndexJob.progressSnapshot()
          if (!outcome.startsWith("succeeded")) notice = outcome
        }
      },
      onDismissSelected = { ids ->
        TextMediaDetector.dismiss(context, ids)
        showCandidates = false
        scope.launch { candidates = TextMediaDetector.refresh(context, force = true) }
      },
    )
  }
}
