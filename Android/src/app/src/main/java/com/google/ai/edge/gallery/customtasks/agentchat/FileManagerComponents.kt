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

package com.google.ai.edge.gallery.customtasks.agentchat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.intents.FileEntryDto

/** One sandbox entry row: folder navigation for directories, export/delete actions for files. */
@Composable
fun FileManagerEntryRow(
  entry: FileEntryDto,
  onOpen: () -> Unit,
  onExport: () -> Unit,
  onDelete: () -> Unit,
  deviceMode: Boolean = false,
  onCopy: () -> Unit = {},
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier =
      Modifier.fillMaxWidth()
        .clickable(enabled = entry.isDirectory, onClick = onOpen)
        .padding(vertical = 6.dp),
  ) {
    Icon(
      if (entry.isDirectory) Icons.Outlined.Folder else Icons.Outlined.Description,
      contentDescription = null,
      modifier = Modifier.size(20.dp),
    )
    Spacer(Modifier.width(10.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (!entry.isDirectory) {
        Text(
          "${entry.sizeBytes} bytes",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    if (!entry.isDirectory) {
      if (deviceMode) {
        IconButton(onClick = onCopy) {
          Icon(
            Icons.Outlined.ContentCopy,
            contentDescription = stringResource(R.string.file_manager_copy_to_sandbox),
          )
        }
      } else {
        IconButton(onClick = onExport) {
          Icon(Icons.Rounded.IosShare, contentDescription = stringResource(R.string.file_manager_export))
        }
        IconButton(onClick = onDelete) {
          Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.delete))
        }
      }
    }
  }
}

/** Dialog choosing which granted folder to export a file into. */
@Composable
fun ExportFolderDialog(
  fileName: String,
  folders: List<String>,
  onPick: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.file_manager_export_to, fileName)) },
    text = {
      Column {
        for (folder in folders) {
          Text(
            folder,
            modifier = Modifier.fillMaxWidth().clickable { onPick(folder) }.padding(vertical = 10.dp),
          )
        }
      }
    },
    confirmButton = {},
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
    },
  )
}