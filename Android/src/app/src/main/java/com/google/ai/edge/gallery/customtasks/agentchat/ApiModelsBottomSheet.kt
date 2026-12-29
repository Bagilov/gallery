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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.agent.api.ApiConnectionCheck
import com.google.ai.edge.gallery.agent.api.ApiConnectionResult
import com.google.ai.edge.gallery.agent.api.ApiProviderConfig
import com.google.ai.edge.gallery.agent.api.ApiProviderRegistryEntryPoint
import dagger.hilt.android.EntryPointAccessors
import java.util.UUID
import kotlinx.coroutines.launch

/** Bottom sheet managing external OpenAI-compatible API providers for the agent. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApiModelsBottomSheet(onDismiss: () -> Unit, onActivationChanged: (Boolean) -> Unit = {}) {
  val context = LocalContext.current
  val registry =
    remember {
      EntryPointAccessors.fromApplication(
        context.applicationContext,
        ApiProviderRegistryEntryPoint::class.java,
      ).apiProviderRegistry()
    }
  val providers by registry.providers.collectAsState()
  val activeId by registry.activeProviderId.collectAsState()
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var showAddDialog by remember { mutableStateOf(false) }
  var editingProvider by remember { mutableStateOf<ApiProviderConfig?>(null) }
  var pendingDelete by remember { mutableStateOf<ApiProviderConfig?>(null) }

  LaunchedEffect(Unit) { registry.refresh() }

  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
    Column(
      modifier =
        Modifier.fillMaxWidth()
          .padding(horizontal = 20.dp)
          .padding(bottom = 24.dp)
          .heightIn(max = 560.dp)
          .verticalScroll(rememberScrollState())
    ) {
      Text(
        stringResource(R.string.api_models_title),
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Medium,
      )
      Spacer(Modifier.height(4.dp))
      Text(
        stringResource(R.string.api_models_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Spacer(Modifier.height(12.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = { showAddDialog = true }) {
          Text(stringResource(R.string.api_add_provider))
        }
        if (activeId != null) {
          TextButton(onClick = {
            registry.activate(null)
            onActivationChanged(false)
          }) {
            Text(stringResource(R.string.api_deactivate))
          }
        }
      }
      Spacer(Modifier.height(12.dp))
      if (providers.isEmpty()) {
        Text(
          stringResource(R.string.api_none),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      for (provider in providers) {
        var menuOpen by remember(provider.id) { mutableStateOf(false) }
        val providerName = provider.displayName.ifBlank { provider.model }
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              providerName,
              fontWeight = FontWeight.Medium,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              "${provider.model} · ${provider.baseUrl}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          if (provider.id == activeId) {
            Text(
              stringResource(R.string.api_active),
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.primary,
              maxLines = 1,
              modifier = Modifier.padding(horizontal = 8.dp),
            )
          } else {
            TextButton(onClick = {
              registry.activate(provider.id)
              onActivationChanged(true)
            }) {
              Text(stringResource(R.string.api_use), maxLines = 1)
            }
          }
          Box {
            IconButton(onClick = { menuOpen = true }) {
              Icon(
                Icons.Rounded.MoreVert,
                contentDescription = stringResource(R.string.api_provider_actions, providerName),
              )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
              DropdownMenuItem(
                text = { Text(stringResource(R.string.api_edit)) },
                onClick = {
                  menuOpen = false
                  editingProvider = provider
                },
              )
              DropdownMenuItem(
                text = { Text(stringResource(R.string.delete)) },
                onClick = {
                  menuOpen = false
                  pendingDelete = provider
                },
              )
            }
          }
        }
      }
    }
  }

  val dialogProvider = editingProvider
  if (showAddDialog || dialogProvider != null) {
    AddApiProviderDialog(
      initial = dialogProvider,
      onSave = { config ->
        registry.save(config)
        showAddDialog = false
        editingProvider = null
      },
      onDismiss = {
        showAddDialog = false
        editingProvider = null
      },
    )
  }

  val toDelete = pendingDelete
  if (toDelete != null) {
    AlertDialog(
      onDismissRequest = { pendingDelete = null },
      title = { Text(stringResource(R.string.api_delete_title)) },
      text = {
        Text(stringResource(R.string.api_delete_message, toDelete.displayName.ifEmpty { toDelete.model }))
      },
      confirmButton = {
        TextButton(
          onClick = {
            registry.delete(toDelete.id)
            onActivationChanged(registry.activeProviderId.value != null)
            pendingDelete = null
          }
        ) {
          Text(stringResource(R.string.delete))
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.cancel)) }
      },
    )
  }
}

@Composable
private fun AddApiProviderDialog(
  initial: ApiProviderConfig? = null,
  onSave: (ApiProviderConfig) -> Unit,
  onDismiss: () -> Unit,
) {
  var name by remember { mutableStateOf(initial?.displayName ?: "") }
  var baseUrl by remember { mutableStateOf(initial?.baseUrl ?: "https://api.openai.com/v1") }
  var apiKey by remember { mutableStateOf("") }
  var model by remember { mutableStateOf(initial?.model ?: "gpt-4o-mini") }
  var testing by remember { mutableStateOf(false) }
  var testResult by remember { mutableStateOf<String?>(null) }
  var testFailed by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val messageOk = stringResource(R.string.api_test_ok)
  val messageModelFound = stringResource(R.string.api_test_model_found)
  val messageModelMissing = stringResource(R.string.api_test_model_missing)
  val messageFailed = stringResource(R.string.api_test_failed)
  val effectiveKey = apiKey.trim().ifEmpty { initial?.apiKey.orEmpty() }
  val trimmedUrl = baseUrl.trim()
  val urlValid = trimmedUrl.startsWith("http://") || trimmedUrl.startsWith("https://")
  val modelValid = model.trim().isNotBlank()
  val valid = urlValid && modelValid
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(
        if (initial != null) stringResource(R.string.api_edit)
        else stringResource(R.string.api_add_provider)
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = name,
          onValueChange = { name = it },
          label = { Text(stringResource(R.string.api_provider_name)) },
          singleLine = true,
        )
        OutlinedTextField(
          value = baseUrl,
          onValueChange = {
            baseUrl = it
            testResult = null
          },
          label = { Text(stringResource(R.string.api_base_url)) },
          singleLine = true,
          isError = !urlValid,
          supportingText =
            if (!urlValid) {
              { Text(stringResource(R.string.api_base_url_invalid)) }
            } else {
              null
            },
        )
        OutlinedTextField(
          value = apiKey,
          onValueChange = {
            apiKey = it
            testResult = null
          },
          label = { Text(stringResource(R.string.api_api_key)) },
          singleLine = true,
          visualTransformation = PasswordVisualTransformation(),
          supportingText =
            if (initial != null) {
              { Text(stringResource(R.string.api_key_keep_hint)) }
            } else {
              null
            },
        )
        OutlinedTextField(
          value = model,
          onValueChange = {
            model = it
            testResult = null
          },
          label = { Text(stringResource(R.string.api_model_id)) },
          singleLine = true,
          isError = !modelValid,
          supportingText =
            if (!modelValid) {
              { Text(stringResource(R.string.api_model_id_required)) }
            } else {
              null
            },
        )
        OutlinedButton(
          enabled = valid && !testing,
          onClick = {
            testing = true
            testResult = null
            scope.launch {
              when (val result = ApiConnectionCheck.check(trimmedUrl, effectiveKey)) {
                is ApiConnectionResult.Ok -> {
                  val modelId = model.trim()
                  val base = messageOk.format(result.modelIds.size)
                  val found = result.modelIds.contains(modelId)
                  testResult =
                    if (found) {
                      "$base · ${messageModelFound.format(modelId)}"
                    } else {
                      "$base · ${messageModelMissing.format(modelId)}"
                    }
                  testFailed = !found
                }
                is ApiConnectionResult.Failed -> {
                  testResult = messageFailed.format(result.message)
                  testFailed = true
                }
              }
              testing = false
            }
          },
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(stringResource(R.string.api_test_connection))
        }
        testResult?.let {
          Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color =
              if (testFailed) {
                MaterialTheme.colorScheme.error
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
          )
        }
      }
    },
    confirmButton = {
      TextButton(
        enabled = valid && !testing,
        onClick = {
          onSave(
            ApiProviderConfig(
              id = initial?.id ?: UUID.randomUUID().toString(),
              displayName = name.ifBlank { model },
              baseUrl = trimmedUrl,
              apiKey = effectiveKey,
              model = model.trim(),
            )
          )
        },
      ) {
        Text(stringResource(R.string.api_save))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
    },
  )
}