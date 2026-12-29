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

package com.google.ai.edge.gallery.tools

import android.content.Context
import android.util.Log
import com.google.ai.edge.gallery.intents.IntentAction
import com.google.ai.edge.gallery.intents.IntentHandler
import com.google.ai.edge.gallery.skills.SkillsProvider
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

private const val TAG = "AGRunIntentTool"

internal const val RUN_INTENT_TOOL_DESCRIPTION =
  "Run an Android intent. It is used to interact with the app to perform certain actions."

internal const val RUN_INTENT_INTENT_PARAM_DESCRIPTION =
  "The intent to run. File intents: read_file, write_file, list_files, search_files, " +
    "find_duplicates, delete_file, " +
    "mkdir, move_file, move_files, organize_files, pick_file, import_device_file, export_file, " +
    "choose_save_directory, list_save_directories, storage_status, request_all_files_access. " +
    "Other intents: " +
    "send_email, send_sms, create_calendar_event, read_calendar_events, " +
    "get_current_date_and_time, schedule_notification, recent_actions, " +
    "list_scheduled_notifications, cancel_scheduled_notification, list_skills, save_skill, " +
    "rollback_skill, improvement_status, commit_improvement, rollback_improvement, " +
    "python_info, python_run, python_pip, describe_photo, media_index, media_search, media_tag, " +
    "media_auto_tag, media_list, media_library, media_index, media_index_status, media_index_stop, " +
    "face_index, face_index_status, face_index_stop, face_collections, face_collection, " +
    "face_rename, face_merge, face_hide, face_move, " +
    "text_library, text_index, text_index_status, text_index_stop, text_search, text_note, " +
    "text_tag, text_list, text_get. " +
    "App control intents (open other apps via deep links, no accessibility needed): " +
    "navigate_to, open_app, dial_phone, open_url, search_web, play_media, set_volume. " +
    "Applet intents (Applet runtime tech.bagilov.applet, headless ContentProvider API): " +
    "applet_info, list_applets, run_applet, install_applet, schedule_applet."

internal const val RUN_INTENT_PARAMETERS_PARAM_DESCRIPTION =
  "A JSON string containing the parameter values required for the intent. For file intents: " +
    "path (sandbox-relative, or an absolute device path such as /sdcard/Download/x.txt), " +
    "content, append, directory ('device' for shared storage, or a granted folder name), " +
    "fileName, destination (target path for move_file, same area as path), paths (array of " +
    "source paths for move_files). mkdir creates a folder; move_file relocates one file or " +
    "folder without deleting it. To organize many files at once, prefer move_files: " +
    "{\"paths\":[\"Download/a.pdf\",\"Download/b.jpg\"],\"destination\":\"Archives\"," +
    "\"directory\":\"device\"} moves them all into one folder in a single call instead of one " +
    "move_file per file. To sort a whole folder for free with the on-device model, call " +
    "organize_files with {\"path\":\"Download\"}: it starts a background process that " +
    "categorizes and moves the files in one pass. To find a file by name or text content, call " +
    "search_files with {\"query\":\"invoice\",\"directory\":\"device\"}: it returns matching " +
    "paths with snippets (set searchContent=false to match names only). To detect duplicate " +
    "files, call find_duplicates with {\"path\":\"Download\",\"directory\":\"device\"}: it " +
    "returns groups of byte-identical files (nothing is deleted). Call storage_status to " +
    "see which storage areas are reachable. " +
    "App control: navigate_to {\"destination\":\"Red Square, Moscow\" or \"55.75,37.62\"," +
    "\"mode\":\"drive|walk|transit|bike\",\"provider\":\"auto|google|yandex_navi|yandex_maps|2gis\"} " +
    "opens a navigator with the route already built (auto picks an installed map app). " +
    "open_app {\"app\":\"Yandex Navigator\" or \"ru.yandex.yandexnavi\"} launches an app by name " +
    "or package. dial_phone {\"phone_number\":\"+79991234567\"} opens the dialer (user taps call). " +
    "open_url {\"url\":\"https://example.com\"} opens a browser. search_web {\"query\":\"...\"} " +
    "runs a web search. play_media {\"query\":\"...\",\"provider\":\"auto|youtube|music\"," +
    "\"volume\":10} opens the media app named by query (e.g. \"Yandex Music\" launches that app) " +
    "or searches YouTube/music; optional volume is a 0..100 percent applied to media volume. " +
    "For 'turn on <app> at N% volume' call play_media with the app name as query and volume N. " +
    "set_volume {\"percent\":10} sets the device-wide media volume (all media apps, not one app) " +
    "to 10% of the maximum; use it for 'set volume to N%'. Copy the user's number into percent " +
    "exactly (30% -> 30, 10% -> 10, 150% -> 150); the result reports the percent actually reached. " +
    "When the user only asks to open a named app (no media), call open_app, not play_media. " +
    "Applets (load the applet-api skill for the full API and DSL): applet_info {} returns the " +
    "runtime API version, primitive capabilities, limits and features. list_applets {} returns installed " +
    "applets with their commands. run_applet {\"name\":\"nfc_read\",\"command\":\"read\"} runs the " +
    "command HEADLESSLY (no UI) and returns its log output; primitives that need the foreground UI " +
    "(nfcread) fail in headless mode. install_applet {\"source\":\"applet name\\n...\", " +
    "\"run_command\":\"cmd\"} validates and publishes applet DSL headlessly and, if run_command is " +
    "given, runs it and returns the output. schedule_applet {\"name\":\"nfc_read\",\"command\":\"read\"," +
    "\"delay_minutes\":10} schedules a notification in 10 minutes whose tap opens the applet UI and " +
    "auto-runs the command (scheduled runs are tap-gated). " +
    "recent_actions {\"limit\":10} lists the last intents the agent executed on this device with " +
    "their parameters and results (use to answer 'what did you do' or to verify the previous " +
    "step). list_scheduled_notifications {} lists pending scheduled notifications; " +
    "cancel_scheduled_notification {\"id\":\"...\"} or {\"title\":\"...\"} cancels matching ones. " +
    "Self-improvement (your own skills): list_skills {} lists skills with built-in/custom and " +
    "selected state. save_skill {\"name\":\"my-skill\",\"description\":\"...\",\"instructions\":\"Markdown " +
    "instructions...\",\"overwrite\":true} creates or updates a custom skill; built-in skills are " +
    "read-only; the previous version is backed up. The skill becomes selected immediately, so " +
    "load_skill {\"skillName\":\"my-skill\"} returns its content in this same session. Use " +
    "rollback_skill {\"name\":\"my-skill\"} to restore the previous version if the new one is worse. " +
    "Loop: load_skill -> analyse a failure -> save_skill (overwrite) -> load_skill/verify -> " +
    "Built-in Python (self-contained, no external app): the app embeds CPython via Pyodide " +
    "(WebAssembly) and runs it headlessly in an isolated WebView. python_info {} shows the Python " +
    "version and installed packages; python_pip {\"packages\":\"numpy faiss-cpu\"} installs " +
    "packages from PyPI with micropip; python_run {\"code\":\"import numpy as np; print(...)\"} " +
    "executes code and returns captured stdout (output capped at 8000 chars, first call loads " +
    "Pyodide from CDN and may take 10-30s). The Pyodide virtual filesystem persists within the " +
    "app session (save/load files for RAG indexes). Use it for numpy/pandas/math/ML/RAG. " +
    "Photo understanding: describe_photo {\"path\":\"/absolute/path/photo.jpg\",\"prompt\":\"optional \"}" +
    " embeds the photo with the on-device EmbeddingGemma model (dim/norm reported when the " +
    "EmbeddingGemma-2 model is downloaded) and asks the local vision Gemma model (Gemma-4-E4B-it if " +
    "downloaded) for a short description of what is on the photo; content:// URIs are accepted too. " +
    "Media library RAG: media_library {\"videos\":true} returns the library overview (images/videos " +
    "count, folders with counts, date range, already-indexed total) — call it first to inspect what " +
    "is on the phone. media_index {\"videos\":true,\"force\":false,\"folder\":\"\",\"date_from_ms\":0," +
    "\"date_to_ms\":0} has NO start limit: it scans the whole library (optionally filtered by " +
    "folder name/path substring and date range when the user asked for a subset) and starts a " +
    "BACKGROUND indexing job kept alive by a foreground service (adaptive pacing, background " +
    "priority) for every unindexed/changed photo and video; it returns immediately with the count " +
    "of queued items, then poll media_index_status {} (running/total/indexed/failed/duplicates/" +
    "remaining/elapsed) and stop with media_index_stop {}; duplicates (same content: size + " +
    "SHA-256 of head/tail) are skipped and never embedded; media_search {\"query\":\"beach at sunset\",\"top_k\":5,\"tag\":\"\"} does " +
    "semantic text search over the index (optional exact tag filter) and returns ids/titles/tags/uris; " +
    "media_tag {\"id\":\"img_123\",\"tags\":[\"beach\",\"sunset\"],\"append\":false,"+
    "\"favorite\":true,\"album\":\"beach\"} sets tags and can also mark the item as a MediaStore "+
    "favorite (shown in the stock gallery 'Favorites') and copy a photo into an album folder "+
    "'AI Agent - <album>' (shown as an album in the stock gallery); " +
    "media_auto_tag {\"ids\":[],\"limit\":5} asks the local vision Gemma model to caption and tag " +
    "untagged (or given) items; media_list {\"tag\":\"beach\",\"limit\":20} lists indexed items. " +
    "media_index runs at background thread priority with adaptive pauses (350 ms when the app is " +
    "open, 20 ms in background, 1.2 s when the phone is warm or battery < 15%) so it does not lag " +
    "the phone. " +
    "People / faces (on-device, separate index face_rag.db, no cloud): face_index " +
    "{\"force\":false,\"folder\":\"\",\"date_from_ms\":0,\"date_to_ms\":0} starts a BACKGROUND " +
    "job that detects faces in every unprocessed/changed photo, aligns and embeds them locally " +
    "(SCRFD + ArcFace, threshold 0.40) and clusters them into people collections kept incrementally; " +
    "poll face_index_status {} (running/total/processed/faces/failed/remaining/elapsed) and stop " +
    "with face_index_stop {}. face_collections {\"include_hidden\":false} lists people collections " +
    "with ids, names, face counts, hidden/locked flags; face_collection {\"id\":1,\"limit\":200} " +
    "returns a person's faces with media ids/uris/dates. Names are assigned ONLY when the user " +
    "explicitly asks (or the agent is told to name a person): face_rename {\"id\":1,\"name\":\"Mom\"}; " +
    "face_merge {\"source\":2,\"target\":1} merges duplicate clusters; face_hide {\"id\":3," +
    "\"hidden\":true} hides/shows a person; face_move {\"faces\":[\"img_1#0\"],\"target\":2} " +
    "moves selected faces from one person to another (target 0 creates a new person). " +
    "People names, hidden/locked flags and centroids are " +
    "included in the AI Gallery metadata backup (schema 2) and restored by centroid similarity; " +
    "unmatched names stay pending until indexing creates a matching cluster. " +
    "Text/notes/scans RAG (same principle, separate index text_rag.db): text_library {} returns " +
    "counts of indexable text files, PDFs/images (scans), notes and indexed docs/chunks, whether " +
    "all-files access and the embedder/OCR are ready. text_index {\"folder\":\"\",\"scans\":true," +
    "\"text\":true,\"force\":false,\"max_pages\":4} starts a BACKGROUND job that reads text files " +
    "(txt/md/code/docx) and OCRs scans (PDF pages and images, offline Tesseract rus+eng) in the " +
    "agent sandbox and in Documents/Download (when all-files access is granted), chunks them, " +
    "embeds with EmbeddingGemma-2 and skips unchanged/duplicate content; poll text_index_status {} " +
    "and stop with text_index_stop {}; narrow with folder (path substring) or max_pages. " +
    "text_search {\"query\":\"...\",\"top_k\":5,\"tag\":\"\",\"kind\":\"\"} searches indexed " +
    "notes/texts/scans by meaning and returns the best matching chunk per document with id, kind, " +
    "title, score, tags and snippet; text_get {\"id\":\"...\",\"max_chars\":6000} returns the full " +
    "stored text of a document (OCR text for scans) to answer questions from it. text_note " +
    "{\"title\":\"...\",\"text\":\"...\",\"tags\":[\"\"],\"id\":\"\"} creates or updates a note " +
    "and indexes it immediately (add \"delete\":true with id to remove one); text_tag " +
    "{\"id\":\"...\",\"tags\":[\"\"],\"append\":false}; text_list {\"tag\":\"\",\"kind\":\"\"," +
    "\"limit\":20}. " +
    "rollback_skill on regression. Every save_skill starts an improvement transaction " +
    "(baseline snapshot -> observe): improvement_status {} shows it; after " +
    "3 consecutive failed actions it rolls back automatically, after 5 successful actions it " +
    "commits; commit_improvement {} / rollback_improvement {} force the outcome; a process crash " +
    "during observation is rolled back on next start."

class RunIntentTool(
  private val context: Context,
  private val skillsProvider: SkillsProvider,
  private val dataStoreRepository: com.google.ai.edge.gallery.data.DataStoreRepository? = null,
) : ToolDefinition {
  override val alwaysAllow: Boolean = true
  override var executionContext: ToolExecutionContext? = null

  /** Run an Android intent */
  @Tool(description = RUN_INTENT_TOOL_DESCRIPTION)
  fun runIntent(
    @ToolParam(description = RUN_INTENT_INTENT_PARAM_DESCRIPTION) intent: String,
    @ToolParam(description = RUN_INTENT_PARAMETERS_PARAM_DESCRIPTION) parameters: String,
  ): Map<String, String> {
    return runBlocking(Dispatchers.Default) {
      if (IntentAction.from(intent) == null) {
        Log.w(TAG, "Intent not found: '$intent'")
        return@runBlocking guardMissingEntityWithSkillFallback(name = intent, type = "Intent")
      }
      Log.d(TAG, "Run intent. Intent: '$intent', parameters: '$parameters'")
      executionContext
        ?.actionChannel
        ?.send(
          SkillProgressToolAction(
            label = "Executing intent \"$intent\"",
            inProgress = true,
            addItemTitle = "Execute intent \"$intent\"",
            addItemDescription = "Parameters: $parameters",
          )
        )
      val res =
        IntentHandler.handleAction(
          context,
          intent,
          parameters,
          { permission ->
            val permissionAction = RequestPermissionToolAction(permission = permission)
            executionContext?.actionChannel?.send(permissionAction)
            permissionAction.result.await()
          },
          dataStoreRepository = dataStoreRepository,
          actionChannel = executionContext?.actionChannel,
        )
      return@runBlocking mapOf("action" to intent, "parameters" to parameters, "result" to res)
    }
  }

  /**
   * Guards against missing entities (tools or intents) by checking if they exist as skills. Returns
   * a failure response with a specific hint to the model to try running it as a skill if it is
   * found in the allowed skills list. This helps guide the model when it gets confused and tries to
   * call a skill as a tool or intent.
   */
  private suspend fun guardMissingEntityWithSkillFallback(
    name: String,
    type: String,
  ): Map<String, String> {
    val isSkill = skillsProvider.loadSkill(name) != null
    val error = if (isSkill) "$type not found. Try to run it as a skill" else "Tool not found"
    return mapOf("error" to error, "status" to "failed")
  }
}
