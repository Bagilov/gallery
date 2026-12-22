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

package com.google.ai.edge.gallery.services.filecategorizer

import android.content.Context
import com.google.ai.edge.gallery.common.getModelStorageDir
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelAllowlist
import com.google.gson.Gson
import java.io.File

/**
 * Finds a downloaded, on-device generative LLM (preferring Gemma) that the file categorizer can run
 * for free, without the UI. It reads the same model allowlist the model manager persists to disk,
 * converts entries with [com.google.ai.edge.gallery.data.AllowedModel.toModel], and keeps only
 * LiteRT-LM chat models whose weight file is already present. Returns null when no local model is
 * downloaded, letting the caller fall back to rules-only categorization.
 */
object LocalGemmaModelSource {
  private const val ALLOWLIST_FILENAME = "model_allowlist.json"

  /** Returns a downloaded local LLM (Gemma preferred), or null when none is available. */
  fun findDownloadedLlm(context: Context): Model? {
    val allowlist = readAllowlist(context) ?: return null
    val candidates =
      allowlist.models
        .filter { it.disabled != true }
        .mapNotNull { runCatching { it.toModel() }.getOrNull() }
        .filter { it.llmProfile != null && it.backendSpec.isLiteRtLm }
        .filter { runCatching { File(it.getPath(context)).exists() }.getOrDefault(false) }
    return candidates.firstOrNull { it.name.contains("gemma", ignoreCase = true) }
      ?: candidates.firstOrNull()
  }

  private fun readAllowlist(context: Context): ModelAllowlist? {
    val file = File(getModelStorageDir(context), ALLOWLIST_FILENAME)
    if (!file.exists()) return null
    return runCatching { Gson().fromJson(file.readText(), ModelAllowlist::class.java) }.getOrNull()
  }
}