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

/**
 * In-process handoff for a prompt the user typed on the home screen. Unlike deep-link queries
 * (untrusted, always confirmed) this value never leaves the app process, so Agent Chat sends it as
 * a normal user message. [consume] returns the value once and clears it.
 */
object AgentPromptHandoff {
  @Volatile var pending: String? = null
  @Volatile var pendingSessionId: String? = null

  /** Returns the pending prompt and clears the slot. */
  fun consume(): String? {
    val value = pending
    pending = null
    return value
  }

  /** Returns the session id to restore and clears the slot. */
  fun consumeSession(): String? {
    val value = pendingSessionId
    pendingSessionId = null
    return value
  }
}
