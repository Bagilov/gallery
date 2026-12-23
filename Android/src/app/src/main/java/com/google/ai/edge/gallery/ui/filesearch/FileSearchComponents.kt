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

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.services.textrag.TextDoc
import com.google.ai.edge.gallery.services.textrag.TextRagFiles
import com.google.ai.edge.gallery.services.textrag.TextSearchApi
import java.util.Locale

/** Compact tiled toggle for the kind filter (All / Notes / Texts / Scans). */
@Composable
internal fun KindTile(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val shape = RoundedCornerShape(8.dp)
  val background =
    if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
  val foreground =
    if (selected) MaterialTheme.colorScheme.onSecondaryContainer
    else MaterialTheme.colorScheme.onSurfaceVariant
  val borderColor =
    if (selected) MaterialTheme.colorScheme.secondary
    else MaterialTheme.colorScheme.outlineVariant
  Box(
    modifier =
      modifier
        .height(34.dp)
        .clip(shape)
        .background(background)
        .border(1.dp, borderColor, shape)
        .clickable(onClick = onClick)
        .padding(horizontal = 6.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelMedium,
      color = foreground,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      textAlign = TextAlign.Center,
    )
  }
}

@Composable
internal fun kindLabel(kind: String): String =
  when (kind) {
    TextRagFiles.KIND_NOTE -> stringResource(R.string.file_search_kind_note)
    TextRagFiles.KIND_SCAN -> stringResource(R.string.file_search_kind_scan)
    else -> stringResource(R.string.file_search_kind_text)
  }

@Composable
internal fun sourceLabel(source: String): String =
  when (source) {
    "documents" -> stringResource(R.string.file_search_source_documents)
    "download" -> stringResource(R.string.file_search_source_download)
    "notes" -> stringResource(R.string.file_search_source_notes)
    "media" -> stringResource(R.string.file_search_source_media)
    else -> stringResource(R.string.file_search_source_sandbox)
  }

/** One search result: title, kind badge, score, snippet and tags. */
@Composable
internal fun SearchResultCard(
  item: TextSearchApi.SearchItem,
  showScore: Boolean,
  onClick: () -> Unit,
) {
  Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          text = kindLabel(item.kind),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.primary,
          fontWeight = FontWeight.SemiBold,
        )
        Text(
          text = item.title,
          style = MaterialTheme.typography.titleSmall,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        if (showScore) {
          Text(
            text = String.format(Locale.US, "%.2f", item.score),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
          )
        }
      }
      Text(
        text = item.snippet,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
      )
      if (item.path.isNotBlank()) {
        Text(
          text = item.path,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        if (item.tags.isNotEmpty()) {
          Text(
            text = item.tags.joinToString(" ") { "#$it" },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
          )
        } else {
          Spacer(modifier = Modifier.weight(1f))
        }
        Text(
          text = sourceLabel(item.source),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

/** Full stored text of a document (for scans this is the OCR result). */
@Composable
internal fun FileDetailDialog(doc: TextDoc, path: String, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Column {
        Text(doc.title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
        Text(
          kindLabel(doc.kind) + " · " + sourceLabel(doc.source),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (path.isNotBlank()) {
          SelectionContainer {
            Text(
              path,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    },
    text = {
      SelectionContainer {
        Text(
          text = doc.text.ifBlank { "—" },
          style = MaterialTheme.typography.bodySmall,
          modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
        )
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.file_search_close)) } },
  )
}

/** Simple note editor: title + text, indexed on save. */
@Composable
internal fun NewNoteDialog(onDismiss: () -> Unit, onSave: (title: String, text: String) -> Unit) {
  var title by remember { mutableStateOf("") }
  var text by remember { mutableStateOf("") }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.file_search_new_note)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = title,
          onValueChange = { title = it },
          singleLine = true,
          label = { Text(stringResource(R.string.file_search_note_title)) },
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = text,
          onValueChange = { text = it },
          label = { Text(stringResource(R.string.file_search_note_text)) },
          minLines = 3,
          maxLines = 8,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = {
      TextButton(enabled = text.isNotBlank(), onClick = { onSave(title, text) }) {
        Text(stringResource(R.string.file_search_save))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.file_search_cancel)) }
    },
  )
}
