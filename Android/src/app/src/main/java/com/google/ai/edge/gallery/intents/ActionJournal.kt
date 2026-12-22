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

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale

/** One recorded agent intent execution. */
data class JournalEntry(
  val timeMs: Long,
  val action: String,
  val parameters: String,
  val result: String,
  /** Runtime correlation id extracted from the result (`job:<id>` / `schedule:<id>`), if any. */
  val correlationId: String = "",
)

/**
 * On-device ring buffer of executed intents so the user and the agent can see what the agent did
 * recently. Stored as tab-separated base64 lines in the app's private files dir; keeps only the
 * newest [MAX_ENTRIES] entries and clips long parameters/results. File operations are pure and
 * unit-tested.
 */
object ActionJournal {
  private const val TAG = "AGActionJournal"
  const val MAX_ENTRIES = 50
  private const val MAX_PARAMS_CHARS = 300
  private const val MAX_RESULT_CHARS = 300
  private const val FILE_NAME = "action_journal.tsv"
  private val CORRELATION = Regex("\\[(job|schedule) ([0-9a-fA-F]{8})\\]")

  internal fun journalFile(context: Context): File = File(context.filesDir, FILE_NAME)

  /** Records one executed intent; never throws (logging failures are swallowed). */
  fun record(context: Context, action: String, parameters: String, result: String) {
    if (action == "recent_actions") return
    val correlation =
      CORRELATION.find(result)?.let { match -> "${match.groupValues[1]}:${match.groupValues[2]}" }.orEmpty()
    runCatching { append(journalFile(context), action, parameters, result, correlationId = correlation) }
      .onFailure { Log.w(TAG, "action journal write failed", it) }
  }

  /** Appends an entry, keeping only the newest [maxEntries]; returns the resulting list. */
  internal fun append(
    file: File,
    action: String,
    parameters: String,
    result: String,
    maxEntries: Int = MAX_ENTRIES,
    nowMs: Long = System.currentTimeMillis(),
    correlationId: String = "",
  ): List<JournalEntry> {
    val entry =
      JournalEntry(
        timeMs = nowMs,
        action = clip(action, 80),
        parameters = clip(parameters, MAX_PARAMS_CHARS),
        result = clip(result, MAX_RESULT_CHARS),
        correlationId = correlationId,
      )
    val entries = (read(file) + entry).takeLast(maxEntries)
    write(file, entries)
    return entries
  }

  /** Removes the journal file (used by the Activity log screen). */
  fun clear(context: Context) {
    runCatching { journalFile(context).delete() }
      .onFailure { Log.w(TAG, "action journal clear failed", it) }
  }

  /** Reads all journal entries in chronological order; corrupt lines are skipped. */
  internal fun read(file: File): List<JournalEntry> {
    if (!file.exists()) return emptyList()
    return file.readLines().mapNotNull { line ->
      val parts = line.split('\t')
      if (parts.size !in 4..5) {
        null
      } else {
        runCatching {
            JournalEntry(
              parts[0].toLong(),
              decode(parts[1]),
              decode(parts[2]),
              decode(parts[3]),
              if (parts.size == 5) decode(parts[4]) else "",
            )
          }
          .getOrNull()
      }
    }
  }

  /** Returns the last [limit] entries as plain lines for the model. */
  fun recent(context: Context, limit: Int): String {
    val entries = read(journalFile(context)).takeLast(limit.coerceIn(1, MAX_ENTRIES))
    if (entries.isEmpty()) return "no actions recorded yet"
    val format = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
    return entries.joinToString("\n") { entry ->
      "${format.format(Date(entry.timeMs))} | ${entry.action} | params=${entry.parameters} | " +
        "result=${entry.result}" +
        (if (entry.correlationId.isNotEmpty()) " | correlation=${entry.correlationId}" else "")
    }
  }

  private fun write(file: File, entries: List<JournalEntry>) {
    file.parentFile?.mkdirs()
    file.writeText(
      entries.joinToString("\n") { entry ->
        listOf(
            entry.timeMs.toString(),
            encode(entry.action),
            encode(entry.parameters),
            encode(entry.result),
            encode(entry.correlationId),
          )
          .joinToString("\t")
      }
    )
  }

  private fun encode(value: String): String =
    Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

  private fun decode(value: String): String =
    String(Base64.getDecoder().decode(value), Charsets.UTF_8)

  private fun clip(text: String, max: Int): String {
    val compact = text.replace(Regex("\\s+"), " ").trim()
    return if (compact.length <= max) compact else compact.take(max) + "…"
  }
}
