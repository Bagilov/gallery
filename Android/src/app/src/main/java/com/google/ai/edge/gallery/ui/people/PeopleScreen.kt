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

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.services.face.FaceDefaults
import com.google.ai.edge.gallery.services.face.FaceFilter
import com.google.ai.edge.gallery.services.face.FaceIndexJob
import com.google.ai.edge.gallery.services.face.FaceStore
import com.google.ai.edge.gallery.services.face.PersonCollection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** People screen: on-device face collections with covers, counts and background indexing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleScreen(navigateUp: () -> Unit, onOpenPerson: (Long) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val lifecycleOwner = LocalLifecycleOwner.current
  val store = remember { FaceStore(context.applicationContext) }
  val snackbarHostState = remember { SnackbarHostState() }
  var collections by remember { mutableStateOf(listOf<PersonCollection>()) }
  var refreshTick by remember { mutableIntStateOf(0) }
  var showHidden by remember { mutableStateOf(false) }
  var menuOpen by remember { mutableStateOf(false) }
  var permissionDenied by remember { mutableStateOf(false) }
  var indexProgress by remember { mutableStateOf(FaceIndexJob.snapshot()) }
  val running = indexProgress.running

  fun showMessage(message: String) {
    scope.launch { snackbarHostState.showSnackbar(message) }
  }

  DisposableEffect(lifecycleOwner, store) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) refreshTick++
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
      store.close()
      FaceCoverCache.trim()
    }
  }

  fun startIndex() {
    scope.launch {
      permissionDenied = false
      val message =
        withContext(Dispatchers.IO) { FaceIndexJob.start(context, FaceFilter()) }
      indexProgress = FaceIndexJob.snapshot()
      if (!indexProgress.running && message.startsWith("failed")) {
        showMessage(message)
      }
      refreshTick++
    }
  }

  val permissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      if (granted) {
        startIndex()
      } else {
        permissionDenied = true
      }
    }

  LaunchedEffect(refreshTick, showHidden) {
    collections = withContext(Dispatchers.IO) { store.collections(showHidden) }
  }
  LaunchedEffect(running) {
    if (!running) return@LaunchedEffect
    while (isActive) {
      delay(1000)
      indexProgress = FaceIndexJob.snapshot()
      if (!indexProgress.running) {
        refreshTick++
        break
      }
    }
  }

  Scaffold(
    snackbarHost = { SnackbarHost(snackbarHostState) },
    topBar = {
      CenterAlignedTopAppBar(
        title = { Text(stringResource(R.string.people_title)) },
        navigationIcon = {
          IconButton(onClick = navigateUp) {
            Icon(
              Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = stringResource(R.string.cd_navigate_back_icon),
            )
          }
        },
        actions = {
          Box {
            IconButton(onClick = { menuOpen = true }) {
              Icon(
                Icons.Rounded.MoreVert,
                contentDescription = stringResource(R.string.dupes_more_options),
              )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
              DropdownMenuItem(
                text = {
                  Text(
                    stringResource(
                      if (running) R.string.people_indexing else R.string.people_index
                    )
                  )
                },
                enabled = !running,
                onClick = {
                  menuOpen = false
                  if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) ==
                      PackageManager.PERMISSION_GRANTED
                  ) {
                    startIndex()
                  } else {
                    permissionLauncher.launch(Manifest.permission.READ_MEDIA_IMAGES)
                  }
                },
              )
              if (running) {
                DropdownMenuItem(
                  text = { Text(stringResource(R.string.people_stop_index)) },
                  onClick = {
                    menuOpen = false
                    scope.launch {
                      withContext(Dispatchers.IO) { FaceIndexJob.stop(context) }
                      indexProgress = FaceIndexJob.snapshot()
                      refreshTick++
                    }
                  },
                )
              }
              DropdownMenuItem(
                text = {
                  Text(
                    stringResource(
                      if (showHidden) R.string.people_hide_hidden else R.string.people_show_hidden
                    )
                  )
                },
                onClick = {
                  menuOpen = false
                  showHidden = !showHidden
                },
              )
            }
          }
        },
      )
    },
  ) { innerPadding ->
    Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
      if (running) {
        val progressText =
          if (indexProgress.total > 0) {
            stringResource(
              R.string.people_indexing_progress,
              indexProgress.processed,
              indexProgress.total,
            )
          } else {
            stringResource(R.string.people_indexing)
          }
        LinearProgressIndicator(
          progress = {
            if (indexProgress.total > 0) {
              indexProgress.processed.toFloat() / indexProgress.total
            } else {
              0f
            }
          },
          modifier =
            Modifier.fillMaxWidth().semantics { contentDescription = progressText },
        )
        Text(
          text = progressText,
          style = MaterialTheme.typography.bodySmall,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
      }
      if (collections.isEmpty() && !running) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            if (permissionDenied) {
              Text(
                text = stringResource(R.string.people_permission_denied),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
              )
              OutlinedButton(
                onClick = {
                  val intent =
                    Intent(
                      Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                      Uri.fromParts("package", context.packageName, null),
                    )
                  context.startActivity(intent)
                }
              ) {
                Text(stringResource(R.string.people_open_settings))
              }
            } else {
              Text(
                text = stringResource(R.string.people_empty),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
              )
            }
          }
        }
      } else {
        LazyVerticalGrid(
          columns = GridCells.Adaptive(150.dp),
          contentPadding = PaddingValues(12.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          items(collections, key = { it.id }) { person ->
            PersonCard(person = person, onClick = { onOpenPerson(person.id) })
          }
        }
      }
    }
  }
}

@Composable
private fun PersonCard(person: PersonCollection, onClick: () -> Unit) {
  val name = FaceDefaults.displayName(person)
  Column(
    modifier =
      Modifier.fillMaxWidth()
        .clip(RoundedCornerShape(16.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant)
        .clickable(onClick = onClick),
  ) {
    Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
      FaceCover(face = person.cover, label = "")
      if (person.hidden) {
        Text(
          text = stringResource(R.string.people_hidden_badge),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onErrorContainer,
          modifier =
            Modifier.align(Alignment.TopStart)
              .padding(8.dp)
              .clip(RoundedCornerShape(8.dp))
              .background(MaterialTheme.colorScheme.errorContainer)
              .padding(horizontal = 6.dp, vertical = 2.dp),
        )
      }
    }
    Column(modifier = Modifier.padding(10.dp)) {
      Text(
        text = name,
        style = MaterialTheme.typography.titleSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = pluralStringResource(R.plurals.people_faces_count, person.count, person.count),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}
