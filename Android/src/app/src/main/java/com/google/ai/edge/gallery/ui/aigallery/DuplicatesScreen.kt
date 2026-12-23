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

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.FilterChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.services.rag.DuplicateFinder
import com.google.ai.edge.gallery.services.rag.DuplicateGroup
import com.google.ai.edge.gallery.services.rag.MediaRagService
import com.google.ai.edge.gallery.services.rag.RagItem
import com.google.ai.edge.gallery.services.rag.RagStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Duplicate cleanup for the AI Gallery: shows exact duplicates (content hash) and visually similar
 * photos (embedding cosine >= adjustable threshold). The AI recommendation keeps the best item
 * (largest file, then oldest) per group and selects the rest; the user can also pick manually and
 * move the selection to the MediaStore trash (system confirmation dialog).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DuplicatesScreen(navigateUp: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var threshold by remember { mutableStateOf(0.95f) }
  var allItems by remember { mutableStateOf(listOf<RagItem>()) }
  var groups by remember { mutableStateOf(listOf<DuplicateGroup>()) }
  var loading by remember { mutableStateOf(true) }
  var selected by remember { mutableStateOf(setOf<String>()) }
  var pendingTrashIds by remember { mutableStateOf(listOf<String>()) }
  var options by remember { mutableStateOf(DuplicateFinder.Options()) }
  var favoriteIds by remember { mutableStateOf(setOf<String>()) }

  fun analyze(items: List<RagItem>, thr: Float) {
    groups = DuplicateFinder.findGroups(items, thr.toDouble())
    selected = emptySet()
  }

  val trashLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
      if (result.resultCode == Activity.RESULT_OK) {
        val ids = pendingTrashIds
        scope.launch {
          withContext(Dispatchers.IO) { RagStore(context).delete(ids) }
          pendingTrashIds = emptyList()
          val fresh = withContext(Dispatchers.IO) {
            MediaRagService.listItems(context, "", DuplicateFinder.MAX_ANALYZED_ITEMS).map { it.item }
          }
          allItems = fresh
          analyze(fresh, threshold)
        }
      } else {
        pendingTrashIds = emptyList()
      }
    }

  LaunchedEffect(Unit) {
    val fresh = withContext(Dispatchers.IO) {
      MediaRagService.listItems(context, "", DuplicateFinder.MAX_ANALYZED_ITEMS).map { it.item }
    }
    allItems = fresh
    favoriteIds = MediaRagService.favoriteIds(context, fresh)
    analyze(fresh, threshold)
    loading = false
  }

  fun trashSelected() {
    val uris = allItems.filter { it.id in selected }.map { Uri.parse(it.uri) }
    if (uris.isEmpty()) return
    pendingTrashIds = selected.toList()
    try {
      val pi = MediaStore.createTrashRequest(context.contentResolver, uris, true)
      trashLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
    } catch (e: Exception) {
      // Fallback for files the app owns: delete directly and drop from the index.
      pendingTrashIds = emptyList()
      scope.launch {
        withContext(Dispatchers.IO) {
          var ok = 0
          for (uri in uris) {
            runCatching { context.contentResolver.delete(uri, null, null) }.onSuccess { if (it > 0) ok++ }
          }
          if (ok == uris.size) RagStore(context).delete(selected)
        }
        val fresh = withContext(Dispatchers.IO) {
          MediaRagService.listItems(context, "", DuplicateFinder.MAX_ANALYZED_ITEMS).map { it.item }
        }
        allItems = fresh
        analyze(fresh, threshold)
      }
    }
  }

  Scaffold(
    topBar = {
      CenterAlignedTopAppBar(
        title = { Text(stringResource(R.string.dupes_title)) },
        navigationIcon = {
          IconButton(onClick = navigateUp) {
            Icon(
              Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = stringResource(R.string.close),
            )
          }
        },
        actions = {
          if (selected.isNotEmpty()) {
            TextButton(onClick = { selected = emptySet() }) {
              Text(stringResource(R.string.dupes_clear_selection))
            }
          }
          TextButton(
            enabled = groups.isNotEmpty(),
            onClick = {
              scope.launch {
                val fav = withContext(Dispatchers.IO) {
                  MediaRagService.favoriteIds(context, allItems)
                }
                favoriteIds = fav
                selected =
                  groups.flatMap { group ->
                    DuplicateFinder.recommendDeleteIds(group, options, fav)
                  }.toSet()
              }
            },
          ) {
            Text(stringResource(R.string.dupes_ai_recommend))
          }
          TextButton(
            enabled = selected.isNotEmpty(),
            onClick = { trashSelected() },
          ) {
            Text(stringResource(R.string.dupes_trash_n, selected.size))
          }
        },
      )
    },
  ) { innerPadding ->
    Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            stringResource(R.string.dupes_threshold, threshold),
            style = MaterialTheme.typography.labelLarge,
          )
          Slider(
            value = threshold,
            onValueChange = {
              threshold = (it * 100).toInt() / 100f
              analyze(allItems, threshold)
            },
            valueRange = 0.80f..1.0f,
          )
        }
      }
      Text(
        stringResource(R.string.dupes_hint, allItems.size),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
      )
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
          .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        FilterChip(
          selected = options.protectFavorites,
          onClick = { options = options.copy(protectFavorites = !options.protectFavorites) },
          label = { Text(stringResource(R.string.dupes_opt_favorite)) },
        )
        FilterChip(
          selected = options.preferCameraOriginals,
          onClick = {
            options = options.copy(preferCameraOriginals = !options.preferCameraOriginals)
          },
          label = { Text(stringResource(R.string.dupes_opt_camera)) },
        )
        FilterChip(
          selected = options.preferResolution,
          onClick = { options = options.copy(preferResolution = !options.preferResolution) },
          label = { Text(stringResource(R.string.dupes_opt_resolution)) },
        )
        FilterChip(
          selected = options.preferLargerSize,
          onClick = { options = options.copy(preferLargerSize = !options.preferLargerSize) },
          label = { Text(stringResource(R.string.dupes_opt_size)) },
        )
      }
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
          loading -> CircularProgressIndicator()
          allItems.isEmpty() -> Text(
            stringResource(R.string.dupes_no_index),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(16.dp),
          )
          groups.isEmpty() -> Text(
            stringResource(R.string.dupes_none, threshold),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(16.dp),
          )
          else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            items(groups, key = { it.key }) { group ->
              DuplicateGroupCard(
                group = group,
                selected = selected,
                options = options,
                favoriteIds = favoriteIds,
                onToggle = { id ->
                  selected = if (id in selected) selected - id else selected + id
                },
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun DuplicateGroupCard(
  group: DuplicateGroup,
  selected: Set<String>,
  options: DuplicateFinder.Options,
  favoriteIds: Set<String>,
  onToggle: (String) -> Unit,
) {
  val recommendedDelete =
    remember(group, options, favoriteIds) {
      DuplicateFinder.recommendDeleteIds(group, options, favoriteIds).toSet()
    }
  // Show the item recommended to keep first so its "keep" badge is always visible even in a long
  // horizontal row (instead of being hidden beyond the screen edge).
  val orderedItems =
    remember(group, recommendedDelete) {
      val keep = group.items.firstOrNull { it.id !in recommendedDelete }
      if (keep == null) group.items else listOf(keep) + group.items.filter { it.id != keep.id }
    }
  Card(modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      val header =
        if (group.exact) {
          stringResource(R.string.dupes_exact, group.items.size)
        } else {
          stringResource(R.string.dupes_similar, group.items.size, group.similarity)
        }
      Text(header, style = MaterialTheme.typography.titleSmall)
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        for (item in orderedItems) {
          val isSelected = item.id in selected
          val isRecDelete = item.id in recommendedDelete
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
              modifier =
                Modifier
                  .size(96.dp)
                  .then(
                    if (isSelected) {
                      Modifier.border(3.dp, MaterialTheme.colorScheme.error)
                    } else {
                      Modifier
                    }
                  )
                  .clickable { onToggle(item.id) }
            ) {
              Thumbnail(uri = item.uri, modifier = Modifier.fillMaxSize())
            }
            Text(
              "${item.title.take(14)} · ${item.sizeBytes / 1024}КБ",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (isRecDelete) {
              Text(
                stringResource(R.string.dupes_ai_delete),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
              )
            } else {
              Text(
                stringResource(R.string.dupes_keep),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
              )
            }
          }
        }
      }
    }
  }
}
