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

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.DriveFolderUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.data.DataStoreRepository
import com.google.ai.edge.gallery.intents.FileEntryDto
import com.google.ai.edge.gallery.intents.FileSystemHandler
import com.google.ai.edge.gallery.intents.SafFileOperations
import com.google.ai.edge.gallery.intents.SharedStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Bottom sheet that manages the agent file sandbox: browse files, import documents from the device
 * filesystem, grant save folders and export sandbox files into them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileManagerBottomSheet(
  dataStoreRepository: DataStoreRepository,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var currentDir by remember { mutableStateOf("") }
  var deviceMode by remember { mutableStateOf(false) }
  var devicePath by remember { mutableStateOf("") }
  var allFilesGranted by remember { mutableStateOf(SharedStorage.isGranted()) }
  var entries by remember { mutableStateOf<List<FileEntryDto>>(emptyList()) }
  var folderNames by remember { mutableStateOf<List<String>>(emptyList()) }
  var refreshTrigger by remember { mutableIntStateOf(0) }
  var banner by remember { mutableStateOf("") }
  var pendingExport by remember { mutableStateOf<String?>(null) }
  var exportChoices by remember { mutableStateOf<List<String>?>(null) }
  val exportDoneFormat = stringResource(R.string.file_manager_export_done)
  val operationFailedFormat = stringResource(R.string.file_manager_operation_failed)
  val importDoneFormat = stringResource(R.string.file_manager_import_done)
  val copiedFormat = stringResource(R.string.file_manager_copied)
  val restartHint = stringResource(R.string.file_manager_restart_hint)

  fun refresh() {
    scope.launch {
      val params =
        if (deviceMode) {
          JSONObject().put("path", devicePath).put("directory", SharedStorage.DEVICE_DIRECTORY)
        } else {
          JSONObject().put("path", currentDir)
        }
      val listed =
        withContext(Dispatchers.IO) {
          runCatching {
              JSONObject(FileSystemHandler.listFiles(context, params.toString()))
                .getJSONArray("files")
                .let { arr ->
                  (0 until arr.length()).map { i ->
                    val obj = arr.getJSONObject(i)
                    FileEntryDto(
                      name = obj.getString("name"),
                      path = obj.getString("path"),
                      isDirectory = obj.getBoolean("isDirectory"),
                      sizeBytes = obj.getLong("sizeBytes"),
                    )
                  }
                }
            }
            .getOrDefault(emptyList())
        }
      entries = listed
      folderNames =
        withContext(Dispatchers.IO) {
          SafFileOperations.grantedTrees(context, dataStoreRepository).map { it.name }
        }
      allFilesGranted = SharedStorage.isGranted()
    }
  }

  LaunchedEffect(currentDir, deviceMode, devicePath, refreshTrigger) { refresh() }

  fun exportTo(file: String, folder: String) {
    scope.launch {
      val result =
        withContext(Dispatchers.IO) {
          runCatching {
              val trees = SafFileOperations.grantedTrees(context, dataStoreRepository)
              val tree = trees.first { it.name == folder }
              val source = java.io.File(FileSystemHandler.rootDir(context), file)
              SafFileOperations.exportFile(context, tree.uri, source, "")
            }
            .fold(
              onSuccess = { String.format(exportDoneFormat, folder) },
              onFailure = { String.format(operationFailedFormat, it.message) },
            )
        }
      banner = result
      refreshTrigger++
    }
  }

  val importLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
      if (uris.isEmpty()) return@rememberLauncherForActivityResult
      scope.launch {
        val imported =
          withContext(Dispatchers.IO) {
            uris.mapNotNull { uri -> runCatching { SafFileOperations.importDocument(context, uri) }.getOrNull() }
          }
        banner = String.format(importDoneFormat, imported.size)
        currentDir = "imports"
        refreshTrigger++
      }
    }

  val treeLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
      if (uri == null) {
        pendingExport = null
        return@rememberLauncherForActivityResult
      }
      scope.launch {
        val name =
          withContext(Dispatchers.IO) {
            runCatching { SafFileOperations.persistTree(context, dataStoreRepository, uri) }.getOrNull()
          }
        val file = pendingExport
        pendingExport = null
        if (name != null && file != null) exportTo(file, name)
        refreshTrigger++
      }
    }

  val allFilesLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
      allFilesGranted = SharedStorage.isGranted()
      if (allFilesGranted) {
        deviceMode = true
        devicePath = ""
        banner = restartHint
      }
      refreshTrigger++
    }

  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
      Text(
        stringResource(R.string.file_manager_title),
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Medium,
      )
      Spacer(Modifier.height(4.dp))
      Text(
        stringResource(R.string.file_manager_sandbox_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Spacer(Modifier.height(12.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = { importLauncher.launch(arrayOf("*/*")) }) {
          Icon(Icons.Outlined.DriveFolderUpload, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(stringResource(R.string.file_manager_import))
        }
        FilledTonalButton(onClick = { treeLauncher.launch(null) }) {
          Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(stringResource(R.string.file_manager_add_folder))
        }
        FilledTonalButton(onClick = {
          if (SharedStorage.isGranted()) {
            deviceMode = true
            devicePath = ""
          } else {
            val intent =
              Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}"),
              )
            runCatching { allFilesLauncher.launch(intent) }
              .onFailure {
                allFilesLauncher.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
              }
          }
        }) {
          Icon(Icons.Outlined.Storage, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(
            if (allFilesGranted) stringResource(R.string.file_manager_browse_device)
            else stringResource(R.string.file_manager_all_files)
          )
        }
      }
      if (folderNames.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        Text(
          stringResource(R.string.file_manager_save_folders),
          style = MaterialTheme.typography.labelLarge,
        )
        for (name in folderNames) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
          ) {
            Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = {
              scope.launch {
                withContext(Dispatchers.IO) {
                  SafFileOperations.forgetTree(context, dataStoreRepository, name)
                }
                refreshTrigger++
              }
            }) {
              Text(stringResource(R.string.file_manager_remove_folder))
            }
          }
        }
      }
      Spacer(Modifier.height(12.dp))
      Row(verticalAlignment = Alignment.CenterVertically) {
        val canGoUp = if (deviceMode) devicePath.isNotEmpty() else currentDir.isNotEmpty()
        if (canGoUp) {
          IconButton(onClick = {
            if (deviceMode) devicePath = devicePath.substringBeforeLast('/', "")
            else currentDir = currentDir.substringBeforeLast('/', "")
          }) {
            Icon(
              Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = stringResource(R.string.file_manager_up),
            )
          }
        }
        Text(
          if (deviceMode) {
            val root = stringResource(R.string.file_manager_device_root)
            if (devicePath.isEmpty()) root else "$root/$devicePath"
          } else {
            if (currentDir.isEmpty()) "/" else "/$currentDir"
          },
          style = MaterialTheme.typography.labelLarge,
          modifier = Modifier.weight(1f),
        )
        if (deviceMode) {
          TextButton(onClick = { deviceMode = false }) {
            Text(stringResource(R.string.file_manager_back_to_sandbox))
          }
        }
        IconButton(onClick = onDismiss) {
          Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.cancel))
        }
      }
      if (banner.isNotEmpty()) {
        Text(
          banner,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(4.dp))
      }
      if (entries.isEmpty()) {
        Text(
          stringResource(R.string.file_manager_empty),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      LazyColumn(modifier = Modifier.fillMaxWidth().height(320.dp)) {
        items(entries, key = { (if (deviceMode) "d:" else "s:") + it.path }) { entry ->
          FileManagerEntryRow(
            entry = entry,
            deviceMode = deviceMode,
            onOpen = { if (deviceMode) devicePath = entry.path else currentDir = entry.path },
            onCopy = {
              scope.launch {
                val result =
                  withContext(Dispatchers.IO) {
                    runCatching { SharedStorage.importToSandbox(context, entry.path) }
                      .fold(
                        onSuccess = { String.format(copiedFormat, it) },
                        onFailure = { String.format(operationFailedFormat, it.message) },
                      )
                  }
                banner = result
                refreshTrigger++
              }
            },
            onExport = {
              val folders = folderNames
              if (folders.isEmpty()) {
                pendingExport = entry.path
                treeLauncher.launch(null)
              } else {
                exportChoices = folders
                pendingExport = entry.path
              }
            },
            onDelete = {
              scope.launch {
                withContext(Dispatchers.IO) {
                  FileSystemHandler.deleteFile(
                    context,
                    JSONObject().put("path", entry.path).toString(),
                  )
                }
                refreshTrigger++
              }
            },
          )
        }
      }
    }
  }

  val choices = exportChoices
  val exportFile = pendingExport
  if (choices != null && exportFile != null) {
    ExportFolderDialog(
      fileName = exportFile,
      folders = choices,
      onPick = { folder ->
        exportChoices = null
        pendingExport = null
        exportTo(exportFile, folder)
      },
      onDismiss = {
        exportChoices = null
        pendingExport = null
      },
    )
  }
}