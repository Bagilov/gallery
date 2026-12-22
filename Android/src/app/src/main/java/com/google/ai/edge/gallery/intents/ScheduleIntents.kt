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
import com.google.ai.edge.gallery.notifications.NotificationScheduleManager
import com.google.ai.edge.gallery.notifications.NotificationScheduleManagerEntryPoint
import com.google.ai.edge.gallery.proto.ScheduledNotification
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@JsonClass(generateAdapter = true) data class RecentActionsParams(val limit: Int = 10)

@JsonClass(generateAdapter = true)
data class CancelScheduledNotificationParams(val id: String = "", val title: String = "")

/**
 * Intents for transparency and schedule management: `recent_actions` reads the [ActionJournal],
 * `list_scheduled_notifications` lists pending notifications and
 * `cancel_scheduled_notification` removes them by id or title substring.
 */
object ScheduleIntents {
  private const val TAG = "AGScheduleIntents"
  private val moshi = Moshi.Builder().build()

  /** Returns the last [RecentActionsParams.limit] journal entries as plain text lines. */
  fun recentActions(context: Context, parameters: String): String {
    val params = parse(RecentActionsParams::class.java, parameters) ?: RecentActionsParams()
    return ActionJournal.recent(context, params.limit)
  }

  /** Lists pending scheduled notifications (gallery) and headless applet schedules, one per line. */
  suspend fun list(context: Context): String {
    val parts = mutableListOf<String>()
    load(context).forEach { parts.add(describe(it)) }
    AppletApi.listSchedules(context)?.forEach { s ->
      parts.add("applet-schedule id=${s.id} | ${s.title} | ${s.line}")
    }
    if (parts.isEmpty()) return "no scheduled notifications"
    return parts.joinToString("\n")
  }

  /** Cancels notifications matching [CancelScheduledNotificationParams.id] or title substring. */
  suspend fun cancel(context: Context, parameters: String): String {
    val params =
      parse(CancelScheduledNotificationParams::class.java, parameters)
        ?: return "failed: invalid cancel_scheduled_notification parameters"
    if (params.id.isBlank() && params.title.isBlank()) {
      return "failed: id or title is required"
    }
    val matches =
      load(context).filter { notification ->
        (params.id.isNotBlank() && notification.id == params.id) ||
          (params.title.isNotBlank() &&
            notification.title.contains(params.title.trim(), ignoreCase = true))
      }
    if (matches.isNotEmpty()) {
      val manager = manager(context)
      matches.forEach { manager.removeNotification(it.id) }
      return "succeeded: cancelled ${matches.size} scheduled notification(s): " +
        matches.joinToString("; ") { "${it.title} (${describe(it)})" }
    }
    // No gallery notification matched: try headless applet schedules in the Applet runtime.
    val appletMatches =
      AppletApi.listSchedules(context)?.filter { schedule ->
        (params.id.isNotBlank() && schedule.id == params.id) ||
          (params.title.isNotBlank() &&
            schedule.title.contains(params.title.trim(), ignoreCase = true))
      }.orEmpty()
    if (appletMatches.isNotEmpty()) {
      val cancelled =
        appletMatches.filter { AppletApi.cancelSchedule(context, it.id) == true }
      if (cancelled.isNotEmpty()) {
        return "succeeded: cancelled ${cancelled.size} applet schedule(s): " +
          cancelled.joinToString("; ") { "${it.title} (${it.line})" }
      }
    }
    return "failed: no scheduled notification matches"
  }

  internal fun describe(notification: ScheduledNotification): String = buildString {
    append("id=${notification.id} | title=\"${notification.title}\"")
    append(" | message=\"${notification.message.take(80)}\"")
    append(" | time=%02d:%02d".format(notification.hour, notification.minute))
    if (notification.hasYear() && notification.hasMonth() && notification.hasDay()) {
      append(" | date=%04d-%02d-%02d".format(notification.year, notification.month, notification.day))
    }
    if (notification.repeatDaily) append(" | repeat_daily=true")
  }

  private suspend fun load(context: Context): List<ScheduledNotification> {
    val manager = manager(context)
    return withTimeoutOrNull(500L) { manager.scheduledNotifications.first { it.isNotEmpty() } }
      ?: manager.scheduledNotifications.value
  }

  private fun manager(context: Context): NotificationScheduleManager =
    EntryPointAccessors.fromApplication(
        context.applicationContext,
        NotificationScheduleManagerEntryPoint::class.java,
      )
      .notificationScheduleManager()

  private fun <T> parse(type: Class<T>, json: String): T? =
    try {
      moshi.adapter(type).fromJson(json)
    } catch (e: Exception) {
      Log.e(TAG, "failed to parse parameters: $json", e)
      null
    }
}
