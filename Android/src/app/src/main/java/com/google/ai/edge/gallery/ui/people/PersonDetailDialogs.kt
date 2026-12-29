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

package com.google.ai.edge.gallery.ui.people

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.services.face.FaceDefaults
import com.google.ai.edge.gallery.services.face.PersonCollection

@Composable
internal fun RenamePersonDialog(
  initialName: String,
  onDismiss: () -> Unit,
  onConfirm: (String) -> Unit,
) {
  var text by remember { mutableStateOf(initialName) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.people_rename_title)) },
    text = {
      OutlinedTextField(
        value = text,
        onValueChange = { text = it.take(100) },
        label = { Text(stringResource(R.string.people_name_hint)) },
        singleLine = true,
      )
    },
    confirmButton = {
      TextButton(enabled = text.isNotBlank(), onClick = { onConfirm(text) }) {
        Text(stringResource(R.string.people_ok))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.people_cancel)) }
    },
  )
}

@Composable
internal fun MergePersonDialog(
  targets: List<PersonCollection>,
  onDismiss: () -> Unit,
  onMerge: (Long) -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.people_merge_title)) },
    text = {
      if (targets.isEmpty()) {
        Text(stringResource(R.string.people_no_merge_targets))
      } else {
        PersonTargetList(targets = targets, onPick = onMerge)
      }
    },
    confirmButton = {},
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.people_cancel)) }
    },
  )
}

@Composable
internal fun MoveFacesDialog(
  targets: List<PersonCollection>,
  onDismiss: () -> Unit,
  onMoveTo: (Long) -> Unit,
  onMoveToNew: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.people_move_title)) },
    text = {
      LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
        item {
          TextButton(onClick = onMoveToNew, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.people_move_new_person))
          }
        }
        items(targets, key = { it.id }) { target ->
          val personName = FaceDefaults.displayName(target)
          val label =
            if (target.hidden) {
              stringResource(
                R.string.people_target_label_hidden,
                personName,
                target.count,
                stringResource(R.string.people_hidden_badge),
              )
            } else {
              stringResource(R.string.people_target_label, personName, target.count)
            }
          TextButton(onClick = { onMoveTo(target.id) }, modifier = Modifier.fillMaxWidth()) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
    },
    confirmButton = {},
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.people_cancel)) }
    },
  )
}

@Composable
private fun PersonTargetList(
  targets: List<PersonCollection>,
  onPick: (Long) -> Unit,
) {
  LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
    items(targets, key = { it.id }) { target ->
      TextButton(onClick = { onPick(target.id) }, modifier = Modifier.fillMaxWidth()) {
        Text(
          stringResource(
            R.string.people_target_label,
            FaceDefaults.displayName(target),
            target.count,
          ),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}
