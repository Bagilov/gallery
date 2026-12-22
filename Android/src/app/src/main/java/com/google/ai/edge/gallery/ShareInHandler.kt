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

package com.google.ai.edge.gallery

import android.content.Intent
import java.net.URLEncoder

/**
 * Turns incoming "share to app" / "process selected text" intents into an agent-chat deep link.
 *
 * The shared text is carried as the `query` parameter of the existing
 * `com.google.ai.edge.gallery://llm_agent_chat/` deep link. The agent chat treats that query as
 * untrusted external input: it is shown in a confirmation dialog and never sent automatically, so a
 * shared payload cannot trigger tools without the user reviewing it first.
 */
object ShareInHandler {
  private const val AGENT_CHAT_DEEPLINK = "com.google.ai.edge.gallery://llm_agent_chat/"

  /** Builds the agent-chat deep link carrying [query] as a URL-encoded `query` parameter. */
  fun buildAgentChatDeepLink(query: String): String =
    AGENT_CHAT_DEEPLINK + "?query=" + URLEncoder.encode(query, "UTF-8").replace("+", "%20")

  /** Extracts the shared text from a SEND (text/plain) or PROCESS_TEXT intent, or null. */
  fun extractSharedText(intent: Intent): String? =
    when {
      intent.action == Intent.ACTION_SEND && intent.type == "text/plain" ->
        intent.getStringExtra(Intent.EXTRA_TEXT)
      intent.action == Intent.ACTION_PROCESS_TEXT ->
        intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
      else -> null
    }

  /** Returns the agent-chat deep link for a share intent with non-blank text, or null. */
  fun deepLinkForShare(intent: Intent): String? =
    extractSharedText(intent)?.takeIf { it.isNotBlank() }?.let { buildAgentChatDeepLink(it) }
}