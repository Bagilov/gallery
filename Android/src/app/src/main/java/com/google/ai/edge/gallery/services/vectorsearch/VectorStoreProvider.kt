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

package com.google.ai.edge.gallery.services.vectorsearch

import android.content.Context
import io.objectbox.BoxStore

/**
 * Process-wide holder for the ObjectBox [BoxStore] backing on-device vector search.
 *
 * A single store is kept open for the lifetime of the process; ObjectBox is safe to share across
 * threads and isolates its own transactions, so callers obtain boxes from the same store.
 */
object VectorStoreProvider {
  private const val DATABASE_NAME = "vector_search"

  @Volatile private var store: BoxStore? = null

  /** Returns the shared store, opening it on first use with the application context. */
  fun store(context: Context): BoxStore {
    store?.let {
      return it
    }
    return synchronized(this) {
      store
        ?: MyObjectBox.builder()
          .androidContext(context.applicationContext)
          .name(DATABASE_NAME)
          .build()
          .also { store = it }
    }
  }

  /** Closes the store and releases native resources; the next [store] call reopens it. */
  fun close() {
    synchronized(this) {
      store?.close()
      store = null
    }
  }
}
