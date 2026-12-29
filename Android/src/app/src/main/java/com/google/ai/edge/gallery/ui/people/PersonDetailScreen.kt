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

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.services.face.FaceDefaults
import com.google.ai.edge.gallery.services.face.FaceRow
import com.google.ai.edge.gallery.services.face.FaceStore
import com.google.ai.edge.gallery.services.face.PersonCollection
import com.google.ai.edge.gallery.services.face.merge
import com.google.ai.edge.gallery.services.face.moveFaces
import com.google.ai.edge.gallery.services.face.moveFacesToNew
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Person detail: face crops grid with rename, hide/show, merge and moving faces. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonDetailScreen(collectionId: Long, navigateUp: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val snackbarHostState = remember { SnackbarHostState() }
  val store = remember { FaceStore(context.applicationContext) }
  var collection by remember { mutableStateOf<PersonCollection?>(null) }
  var faces by remember { mutableStateOf(listOf<FaceRow>()) }
  var refreshTick by remember { mutableIntStateOf(0) }
  var menuOpen by remember { mutableStateOf(false) }
  var showRename by remember { mutableStateOf(false) }
  var showMerge by remember { mutableStateOf(false) }
  var mergeTargets by remember { mutableStateOf(listOf<PersonCollection>()) }
  var selecting by remember(collectionId) { mutableStateOf(false) }
  var selectedIds by remember(collectionId) { mutableStateOf(setOf<String>()) }
  var showMove by remember { mutableStateOf(false) }
  var moveTargets by remember { mutableStateOf(listOf<PersonCollection>()) }

  DisposableEffect(store) {
    onDispose { store.close() }
  }

  fun showMessage(message: String) {
    scope.launch { snackbarHostState.showSnackbar(message) }
  }
  LaunchedEffect(collectionId, refreshTick) {
    val loaded =
      withContext(Dispatchers.IO) {
        store.collection(collectionId) to store.facesForCollection(collectionId, 5000)
      }
    collection = loaded.first
    faces = loaded.second
  }

  fun exitSelection() {
    selecting = false
    selectedIds = emptySet()
  }

  fun openMoveDialog() {
    if (selectedIds.isEmpty()) return
    scope.launch {
      moveTargets =
        withContext(Dispatchers.IO) {
          store.collections(includeHidden = true).filter { it.id != collectionId }
        }
      showMove = true
    }
  }

  fun performMove(targetId: Long?) {
    val ids = selectedIds.toList()
    if (ids.isEmpty()) return
    showMove = false
    scope.launch {
      val result =
        withContext(Dispatchers.IO) {
          val message =
            if (targetId == null) store.moveFacesToNew(ids) else store.moveFaces(ids, targetId)
          message to (store.collection(collectionId) != null)
        }
      if (!result.first.startsWith("succeeded")) {
        showMessage(context.getString(R.string.people_move_failed, result.first))
        return@launch
      }
      showMessage(
        context.resources.getQuantityString(R.plurals.people_move_done, ids.size, ids.size)
      )
      exitSelection()
      if (result.second) refreshTick++ else navigateUp()
    }
  }

  BackHandler(enabled = selecting) { exitSelection() }

  val title =
    when {
      selecting && selectedIds.isNotEmpty() ->
        pluralStringResource(R.plurals.people_selected_count, selectedIds.size, selectedIds.size)
      selecting -> stringResource(R.string.people_select_faces)
      else ->
        collection?.let { FaceDefaults.displayName(it) }
          ?: stringResource(R.string.people_person_title)
    }

  Scaffold(
    snackbarHost = { SnackbarHost(snackbarHostState) },
    topBar = {
      CenterAlignedTopAppBar(
        title = {
          Column {
            Text(title, maxLines = 1)
            if (!selecting) {
              collection?.let {
                Text(
                  text = pluralStringResource(R.plurals.people_faces_count, it.count, it.count),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        },
        navigationIcon = {
          IconButton(onClick = { if (selecting) exitSelection() else navigateUp() }) {
            Icon(
              imageVector =
                if (selecting) Icons.Rounded.Close
                else Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription =
                stringResource(
                  if (selecting) {
                    R.string.people_clear_selection
                  } else {
                    R.string.cd_navigate_back_icon
                  }
                ),
            )
          }
        },
        actions = {
          if (selecting) {
            TextButton(enabled = selectedIds.isNotEmpty(), onClick = { openMoveDialog() }) {
              Text(stringResource(R.string.people_move))
            }
          } else {
            Box {
              IconButton(onClick = { menuOpen = true }) {
                Icon(
                  Icons.Rounded.MoreVert,
                  contentDescription = stringResource(R.string.dupes_more_options),
                )
              }
              DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                  text = { Text(stringResource(R.string.people_rename)) },
                  onClick = {
                    menuOpen = false
                    showRename = true
                  },
                )
                DropdownMenuItem(
                  text = {
                    Text(
                      stringResource(
                        if (collection?.hidden == true) R.string.people_unhide
                        else R.string.people_hide
                      )
                    )
                  },
                  onClick = {
                    menuOpen = false
                    val hidden = collection?.hidden != true
                    scope.launch {
                      withContext(Dispatchers.IO) { store.setHidden(collectionId, hidden) }
                      if (hidden) navigateUp() else refreshTick++
                    }
                  },
                )
                DropdownMenuItem(
                  text = { Text(stringResource(R.string.people_merge)) },
                  onClick = {
                    menuOpen = false
                    scope.launch {
                      mergeTargets =
                        withContext(Dispatchers.IO) {
                          store.collections(includeHidden = false)
                            .filter { it.id != collectionId }
                        }
                      showMerge = true
                    }
                  },
                )
                DropdownMenuItem(
                  text = { Text(stringResource(R.string.people_select_faces)) },
                  onClick = {
                    menuOpen = false
                    selecting = true
                    selectedIds = emptySet()
                  },
                )
              }
            }
          }
        },
      )
    },
  ) { innerPadding ->
    if (faces.isEmpty()) {
      Box(
        modifier = Modifier.fillMaxSize().padding(innerPadding).padding(24.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(stringResource(R.string.people_no_faces), style = MaterialTheme.typography.bodyLarge)
      }
    } else {
      PersonFaceGrid(
        faces = faces,
        selectedIds = selectedIds,
        onToggle = { id ->
          if (!selecting) selecting = true
          selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
        },
        modifier = Modifier.fillMaxSize().padding(innerPadding),
      )
    }
  }

  if (showRename) {
    RenamePersonDialog(
      initialName = collection?.name.orEmpty(),
      onDismiss = { showRename = false },
      onConfirm = { name ->
        showRename = false
        scope.launch {
          val ok = withContext(Dispatchers.IO) { store.rename(collectionId, name) }
          if (!ok) {
            showMessage(context.getString(R.string.people_rename_failed))
          }
          refreshTick++
        }
      },
    )
  }

  if (showMerge) {
    MergePersonDialog(
      targets = mergeTargets,
      onDismiss = { showMerge = false },
      onMerge = { targetId ->
        showMerge = false
        scope.launch {
          val message = withContext(Dispatchers.IO) { store.merge(collectionId, targetId) }
          if (message.startsWith("succeeded")) {
            showMessage(context.getString(R.string.people_merge_done))
            navigateUp()
          } else {
            showMessage(context.getString(R.string.people_merge_failed))
            refreshTick++
          }
        }
      },
    )
  }

  if (showMove) {
    MoveFacesDialog(
      targets = moveTargets,
      onDismiss = { showMove = false },
      onMoveTo = { targetId -> performMove(targetId) },
      onMoveToNew = { performMove(null) },
    )
  }
}
