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

package com.google.ai.edge.gallery.ui.applets

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.intents.AppletBridge
import com.google.ai.edge.gallery.intents.AppletCatalogClient
import com.google.ai.edge.gallery.intents.InstalledApplet

/**
 * Lists applets installed in the Applet runtime and lets the user run any of their commands with
 * one tap (via the same deep link the agent uses), or open the Applet app itself.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppletsScreen(navigateUp: () -> Unit) {
  val context = LocalContext.current
  var applets by remember { mutableStateOf<List<InstalledApplet>?>(null) }
  val scope = rememberCoroutineScope()
  LaunchedEffect(Unit) { applets = AppletCatalogClient.listAsync(context) }
  Scaffold(
    topBar = {
      CenterAlignedTopAppBar(
        title = { Text(stringResource(R.string.drawer_applets_label)) },
        navigationIcon = {
          IconButton(onClick = navigateUp) {
            Icon(
              Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = stringResource(R.string.close),
            )
          }
        },
        actions = {
          TextButton(
            onClick = { scope.launch { applets = AppletCatalogClient.listAsync(context) } }
          ) {
            Text(stringResource(R.string.refresh))
          }
        },
      )
    },
  ) { innerPadding ->
    val list = applets
    when {
      list == null -> {
        Box(
          modifier = Modifier.fillMaxSize().padding(innerPadding),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            stringResource(R.string.applet_app_not_installed),
            style = MaterialTheme.typography.bodyLarge,
          )
        }
      }
      list.isEmpty() -> {
        Box(
          modifier = Modifier.fillMaxSize().padding(innerPadding),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            stringResource(R.string.applets_empty),
            style = MaterialTheme.typography.bodyLarge,
          )
        }
      }
      else -> {
        LazyColumn(
          modifier = Modifier.fillMaxSize().padding(innerPadding),
          contentPadding = PaddingValues(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          items(list) { applet -> AppletCard(applet) { name, command ->
            val result = AppletBridge.runAppletDirect(context, name, command)
            Toast.makeText(context, result, Toast.LENGTH_SHORT).show()
          } }
        }
      }
    }
  }
}

@Composable
private fun AppletCard(applet: InstalledApplet, onRunCommand: (String, String) -> Unit) {
  Card(modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(applet.name, style = MaterialTheme.typography.titleMedium)
      if (applet.description.isNotEmpty()) {
        Text(
          applet.description,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      if (applet.capabilities.isNotEmpty()) {
        Text(
          "capabilities: ${applet.capabilities.joinToString(", ")}",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        for (command in applet.commands) {
          TextButton(onClick = { onRunCommand(applet.name, command) }) { Text(command) }
        }
      }
    }
  }
}
