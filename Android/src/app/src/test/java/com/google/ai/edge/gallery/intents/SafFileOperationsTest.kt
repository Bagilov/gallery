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

package com.google.ai.edge.gallery.intents

import org.junit.Assert.assertEquals
import org.junit.Test

class SafFileOperationsTest {
  @Test
  fun uniqueName_returns_base_when_free() {
    assertEquals("todo.txt", SafFileOperations.uniqueName(emptySet(), "todo.txt"))
  }

  @Test
  fun uniqueName_appends_counter_before_extension() {
    assertEquals(
      "todo (1).txt",
      SafFileOperations.uniqueName(setOf("todo.txt"), "todo.txt"),
    )
    assertEquals(
      "todo (2).txt",
      SafFileOperations.uniqueName(setOf("todo.txt", "todo (1).txt"), "todo.txt"),
    )
  }

  @Test
  fun uniqueName_handles_names_without_extension() {
    assertEquals("notes (1)", SafFileOperations.uniqueName(setOf("notes"), "notes"))
  }

  @Test
  fun uniqueName_handles_dotfiles() {
    assertEquals(".env (1)", SafFileOperations.uniqueName(setOf(".env"), ".env"))
  }
}