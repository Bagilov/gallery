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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.services.textrag.TextIndexJob
import com.google.ai.edge.gallery.services.textrag.TextRagFiles
import com.google.ai.edge.gallery.services.textrag.TextRagSources
import com.google.ai.edge.gallery.services.textrag.TextSearchApi

/** Top bar of the smart file search screen with index/note actions in the overflow menu. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileSearchTopBar(
  jobRunning: Boolean,
  onBack: () -> Unit,
  onStop: () -> Unit,
  onIndex: (TextRagSources.Filter) -> Unit,
  onNewNote: () -> Unit,
) {
  var menuOpen by remember { mutableStateOf(false) }
  TopAppBar(
    title = { Text(stringResource(R.string.file_search_title)) },
    navigationIcon = {
      IconButton(onClick = onBack) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
      }
    },
    actions = {
      IconButton(onClick = { menuOpen = true }) {
        Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.file_search_title))
      }
      DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
        if (jobRunning) {
          DropdownMenuItem(
            text = { Text(stringResource(R.string.file_search_stop)) },
            onClick = {
              menuOpen = false
              onStop()
            },
          )
        } else {
          DropdownMenuItem(
            text = { Text(stringResource(R.string.file_search_index_new)) },
            onClick = {
              menuOpen = false
              onIndex(TextRagSources.Filter(scans = true))
            },
          )
          DropdownMenuItem(
            text = { Text(stringResource(R.string.file_search_index_texts)) },
            onClick = {
              menuOpen = false
              onIndex(TextRagSources.Filter(scans = false))
            },
          )
          DropdownMenuItem(
            text = { Text(stringResource(R.string.file_search_index_all)) },
            onClick = {
              menuOpen = false
              onIndex(TextRagSources.Filter(force = true))
            },
          )
          DropdownMenuItem(
            text = { Text(stringResource(R.string.file_search_new_note)) },
            onClick = {
              menuOpen = false
              onNewNote()
            },
          )
        }
      }
    },
  )
}

/** Query field, kind filter, indexing progress/stats and setup hints. */
@Composable
internal fun FileSearchControls(
  query: String,
  onQueryChange: (String) -> Unit,
  onSearchSubmit: () -> Unit,
  kind: String,
  onKindChange: (String) -> Unit,
  stats: TextSearchApi.Stats,
  job: TextIndexJob.Progress,
  notice: String?,
  searchError: String?,
  onIndex: () -> Unit,
  onStop: () -> Unit,
  onGrant: () -> Unit,
) {
  OutlinedTextField(
    value = query,
    onValueChange = onQueryChange,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    placeholder = { Text(stringResource(R.string.file_search_hint)) },
    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
    trailingIcon = {
      if (query.isNotEmpty()) {
        IconButton(onClick = { onQueryChange("") }) {
          Icon(Icons.Rounded.Close, contentDescription = null)
        }
      }
    },
    singleLine = true,
    shape = RoundedCornerShape(28.dp),
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    keyboardActions = KeyboardActions(onSearch = { onSearchSubmit() }),
  )
  Row(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    KindTile(stringResource(R.string.file_search_kind_all), kind == "", { onKindChange("") }, Modifier.weight(1f))
    KindTile(
      stringResource(R.string.file_search_kind_notes),
      kind == TextRagFiles.KIND_NOTE,
      { onKindChange(TextRagFiles.KIND_NOTE) },
      Modifier.weight(1f),
    )
    KindTile(
      stringResource(R.string.file_search_kind_texts),
      kind == TextRagFiles.KIND_TEXT,
      { onKindChange(TextRagFiles.KIND_TEXT) },
      Modifier.weight(1f),
    )
    KindTile(
      stringResource(R.string.file_search_kind_scans),
      kind == TextRagFiles.KIND_SCAN,
      { onKindChange(TextRagFiles.KIND_SCAN) },
      Modifier.weight(1f),
    )
  }
  if (job.running) {
    IndexingProgress(job = job, onStop = onStop)
  } else {
    IndexSummary(stats = stats, onIndex = onIndex)
  }
  notice?.let { message ->
    Text(
      text = message,
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.tertiary,
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
    )
  }
  if (!stats.allFilesAccess) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = stringResource(R.string.file_search_grant_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.weight(1f),
      )
      TextButton(onClick = onGrant) { Text(stringResource(R.string.file_search_grant)) }
    }
  }
  if (!stats.embedderReady) {
    Text(
      text = stringResource(R.string.file_search_embedder_missing),
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.error,
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
    )
  }
  searchError?.let { message ->
    Text(
      text = message,
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.error,
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
    )
  }
}

@Composable
private fun IndexingProgress(job: TextIndexJob.Progress, onStop: () -> Unit) {
  Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
    LinearProgressIndicator(
      progress = { if (job.total > 0) job.indexed.toFloat() / job.total else 0f },
      modifier = Modifier.fillMaxWidth(),
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        text =
          stringResource(R.string.file_search_indexing, job.indexed, job.total, job.ocr) +
            if (job.failed > 0) " · failed ${job.failed}" else "",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.weight(1f),
      )
      TextButton(onClick = onStop) { Text(stringResource(R.string.file_search_stop)) }
    }
  }
}

@Composable
private fun IndexSummary(stats: TextSearchApi.Stats, onIndex: () -> Unit) {
  Row(
    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text =
        stringResource(
          R.string.file_search_stats,
          stats.docs,
          stats.chunks,
          stats.textFiles,
          stats.pdfs,
          stats.images,
        ),
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      maxLines = 2,
      modifier = Modifier.weight(1f),
    )
    TextButton(enabled = stats.embedderReady, onClick = onIndex) {
      Text(stringResource(R.string.file_search_index))
    }
  }
}
