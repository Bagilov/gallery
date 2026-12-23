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

package com.google.ai.edge.gallery.data

/**
 * Process-wide view of the currently known models (tasks + supplementary), updated by
 * [com.google.ai.edge.gallery.ui.modelmanager.ModelManagerViewModel] whenever its UI state is
 * rebuilt. Lets services (e.g. photo description) look up the same [Model] instances that own the
 * loaded engines without holding a ViewModel reference.
 */
object ModelRegistry {
  @Volatile private var models: List<Model> = emptyList()

  fun update(list: List<Model>) {
    models = list
  }

  fun all(): List<Model> = models

  fun find(name: String): Model? = models.firstOrNull { it.name == name }

  fun findFirst(predicate: (Model) -> Boolean): Model? = models.firstOrNull(predicate)
}
