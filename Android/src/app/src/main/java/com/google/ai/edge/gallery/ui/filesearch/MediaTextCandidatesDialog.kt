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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.services.textrag.TextMediaDetector
import com.google.ai.edge.gallery.ui.aigallery.Thumbnail
import java.util.Locale

/**
 * Review dialog for photos detected as text-like (screenshots, scans, notes): the user selects
 * which photos to OCR and add to the text search index, or dismisses them.
 */
@Composable
internal fun MediaTextCandidatesDialog(
  candidates: List<TextMediaDetector.Candidate>,
  onClose: () -> Unit,
  onRecognize: (List<String>) -> Unit,
  onDismissSelected: (List<String>) -> Unit,
) {
  var selected by remember(candidates) { mutableStateOf(candidates.map { it.mediaId }.toSet()) }
  AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.text_photos_review_title)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
          text = stringResource(R.string.text_photos_review_hint),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
          modifier = Modifier.fillMaxWidth().clickable {
            selected =
              if (selected.size == candidates.size) emptySet()
              else candidates.map { it.mediaId }.toSet()
          },
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Checkbox(
            checked = selected.size == candidates.size,
            onCheckedChange = { value ->
              selected = if (value) candidates.map { it.mediaId }.toSet() else emptySet()
            },
          )
          Text(stringResource(R.string.text_photos_select_all), style = MaterialTheme.typography.bodyMedium)
        }
        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
          items(candidates, key = { it.mediaId }) { candidate ->
            val checked = candidate.mediaId in selected
            Row(
              modifier =
                Modifier.fillMaxWidth()
                  .clickable {
                    selected =
                      if (checked) selected - candidate.mediaId else selected + candidate.mediaId
                  }
                  .padding(vertical = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Checkbox(
                checked = checked,
                onCheckedChange = { value ->
                  selected = if (value) selected + candidate.mediaId else selected - candidate.mediaId
                },
              )
              Thumbnail(
                uri = candidate.item.uri,
                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)),
              )
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = candidate.item.title,
                  style = MaterialTheme.typography.bodyMedium,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  text = String.format(Locale.US, "%.2f", candidate.score),
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.primary,
                )
              }
            }
          }
        }
        TextButton(
          enabled = selected.isNotEmpty(),
          onClick = { onDismissSelected(selected.toList()) },
        ) {
          Text(stringResource(R.string.text_photos_dismiss_selected))
        }
      }
    },
    confirmButton = {
      TextButton(enabled = selected.isNotEmpty(), onClick = { onRecognize(selected.toList()) }) {
        Text(stringResource(R.string.text_photos_recognize_selected, selected.size))
      }
    },
    dismissButton = {
      TextButton(onClick = onClose) { Text(stringResource(R.string.file_search_cancel)) }
    },
  )
}

/** Compact suggestion card shown in Smart file search when text-like photos are found. */
@Composable
internal fun MediaTextSuggestionCard(
  count: Int,
  onReview: () -> Unit,
  onDismissAll: () -> Unit,
) {
  androidx.compose.material3.Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(stringResource(R.string.text_photos_card_title), style = MaterialTheme.typography.titleSmall)
      Text(
        text = stringResource(R.string.text_photos_card_body, count),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        TextButton(onClick = onDismissAll) { Text(stringResource(R.string.text_photos_dismiss)) }
        TextButton(onClick = onReview) { Text(stringResource(R.string.text_photos_review)) }
      }
    }
  }
}
