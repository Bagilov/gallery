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
// Size exception (>300 lines): legacy monolithic intent dispatcher kept as one when/enum table;
// new file-system logic lives in FileSystemHandler/SafIntentHandler/SafFileOperations.
package com.google.ai.edge.gallery.intents

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.util.Log
import androidx.core.content.ContextCompat.checkSelfPermission
import androidx.core.net.toUri
import com.google.ai.edge.gallery.notifications.NotificationScheduleManagerEntryPoint
import com.google.ai.edge.gallery.proto.ScheduledNotification
import com.google.ai.edge.gallery.services.filecategorizer.FileCategorizationIntent
import com.google.ai.edge.gallery.selfimprove.SelfImprovementManager
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import dagger.hilt.android.EntryPointAccessors
import java.lang.Exception
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import com.google.ai.edge.gallery.services.AgentBackground

@JsonClass(generateAdapter = true)
data class SendEmailParams(
  val extra_email: String,
  val extra_subject: String,
  val extra_text: String,
)

@JsonClass(generateAdapter = true)
data class SendSmsParams(val phone_number: String, val sms_body: String)

@JsonClass(generateAdapter = true)
data class CreateCalendarEventParams(
  val title: String,
  val description: String,
  val begin_time: String,
  val end_time: String,
)

@JsonClass(generateAdapter = true) data class ReadCalendarEventsParams(val date: String)

@JsonClass(generateAdapter = true)
data class CalendarEventDto(
  val title: String,
  val description: String,
  val begin_time: String,
  val end_time: String,
)

@JsonClass(generateAdapter = true)
data class ReadCalendarEventsResponse(val events: List<CalendarEventDto>)

enum class IntentAction(val action: String) {
  SEND_EMAIL("send_email"),
  SEND_SMS("send_sms"),
  CREATE_CALENDAR_EVENT("create_calendar_event"),
  READ_CALENDAR_EVENTS("read_calendar_events"),
  GET_CURRENT_DATE_AND_TIME("get_current_date_and_time"),
  SCHEDULE_NOTIFICATION("schedule_notification"),
  RECENT_ACTIONS("recent_actions"),
  LIST_SCHEDULED_NOTIFICATIONS("list_scheduled_notifications"),
  CANCEL_SCHEDULED_NOTIFICATION("cancel_scheduled_notification"),
  READ_FILE("read_file"),
  WRITE_FILE("write_file"),
  LIST_FILES("list_files"),
  SEARCH_FILES("search_files"),
  FIND_DUPLICATES("find_duplicates"),
  DELETE_FILE("delete_file"),
  MKDIR("mkdir"),
  MOVE_FILE("move_file"),
  MOVE_FILES("move_files"),
  ORGANIZE_FILES("organize_files"),
  PICK_FILE("pick_file"),
  IMPORT_DEVICE_FILE("import_device_file"),
  EXPORT_FILE("export_file"),
  CHOOSE_SAVE_DIRECTORY("choose_save_directory"),
  LIST_SAVE_DIRECTORIES("list_save_directories"),
  STORAGE_STATUS("storage_status"),
  REQUEST_ALL_FILES_ACCESS("request_all_files_access"),
  NAVIGATE_TO("navigate_to"),
  OPEN_APP("open_app"),
  DIAL_PHONE("dial_phone"),
  OPEN_URL("open_url"),
  SEARCH_WEB("search_web"),
  PLAY_MEDIA("play_media"),
  RUN_APPLET("run_applet"),
  LIST_APPLETS("list_applets"),
  APPLET_INFO("applet_info"),
  LIST_SKILLS("list_skills"),
  SAVE_SKILL("save_skill"),
  ROLLBACK_SKILL("rollback_skill"),
  IMPROVEMENT_STATUS("improvement_status"),
  COMMIT_IMPROVEMENT("commit_improvement"),
  ROLLBACK_IMPROVEMENT("rollback_improvement"),
  PYTHON_INFO("python_info"),
  PYTHON_RUN("python_run"),
  PYTHON_PIP("python_pip"),
  DESCRIBE_PHOTO("describe_photo"),
  MEDIA_LIBRARY("media_library"),
  MEDIA_INDEX("media_index"),
  MEDIA_INDEX_STATUS("media_index_status"),
  MEDIA_INDEX_STOP("media_index_stop"),
  MEDIA_SEARCH("media_search"),
  MEDIA_TAG("media_tag"),
  MEDIA_AUTO_TAG("media_auto_tag"),
  MEDIA_LIST("media_list"),
  FACE_INDEX("face_index"),
  FACE_INDEX_STATUS("face_index_status"),
  FACE_INDEX_STOP("face_index_stop"),
  FACE_COLLECTIONS("face_collections"),
  FACE_COLLECTION("face_collection"),
  FACE_RENAME("face_rename"),
  FACE_MERGE("face_merge"),
  FACE_HIDE("face_hide"),
  FACE_MOVE("face_move"),
  TEXT_LIBRARY("text_library"),
  TEXT_INDEX("text_index"),
  TEXT_INDEX_STATUS("text_index_status"),
  TEXT_INDEX_STOP("text_index_stop"),
  TEXT_SEARCH("text_search"),
  TEXT_NOTE("text_note"),
  TEXT_TAG("text_tag"),
  TEXT_LIST("text_list"),
  TEXT_GET("text_get"),
  INSTALL_APPLET("install_applet"),
  SCHEDULE_APPLET("schedule_applet"),
  SET_VOLUME("set_volume");

  companion object {
    fun from(action: String): IntentAction? = entries.find { it.action == action }
  }
}

@JsonClass(generateAdapter = true)
data class ScheduleNotificationParams(
  val title: String,
  val message: String,
  val hour: Int,
  val minute: Int,
  val deeplink: String? = null,
  val task_id: String? = null,
  val model_name: String? = null,
  val year: Int? = null,
  val month: Int? = null,
  val day: Int? = null,
  val repeat_daily: Boolean? = null,
)

object IntentHandler {
  private const val TAG = "IntentHandler"

  /**
   * Executes an intent and records it in the on-device [ActionJournal] (transparency and the
   * `recent_actions` intent). The journal write never throws.
   */
  suspend fun handleAction(
    context: Context,
    action: String,
    parameters: String,
    // requestPermission is a suspend function that takes a permission string and returns true if
    // the permission is granted, false otherwise.
    requestPermission: suspend (String) -> Boolean,
    dataStoreRepository: com.google.ai.edge.gallery.data.DataStoreRepository? = null,
    actionChannel: kotlinx.coroutines.channels.SendChannel<com.google.ai.edge.gallery.tools.ToolAction>? = null,
  ): String {
    val backgroundTag = "intent:$action"
    val isLongRunning = action in BACKGROUND_ACTIONS
    if (isLongRunning) {
      AgentBackground.start(context, backgroundTag, backgroundLabel(action))
    }
    val result =
      try {
        handleActionInternal(
          context = context,
          action = action,
          parameters = parameters,
          requestPermission = requestPermission,
          dataStoreRepository = dataStoreRepository,
          actionChannel = actionChannel,
        )
      } finally {
        if (isLongRunning) AgentBackground.stop(context, backgroundTag)
      }
    SelfImprovementManager.recordActionResult(context, action, result)
    ActionJournal.record(context, action, parameters, result)
    return result
  }

  /** Intents that can run for many seconds and therefore keep the process in the foreground. */
  private val BACKGROUND_ACTIONS: Set<String> =
    setOf(
      "describe_photo",
      "media_index",
      "media_auto_tag",
      "face_index",
      "text_index",
      "text_note",
      "python_run",
      "python_pip",
      "install_applet",
      "run_applet",
      "self_improve",
    )

  private fun backgroundLabel(action: String): String =
    when (action) {
      "media_index" -> "Индексация фото и видео…"
      "media_auto_tag" -> "Авто-тегирование медиа…"
      "face_index" -> "Индексация лиц…"
      "text_index" -> "Индексация текстов и сканов…"
      "text_note" -> "Сохранение заметки…"
      "describe_photo" -> "Описание фото…"
      "python_run", "python_pip" -> "Выполнение Python…"
      "install_applet", "run_applet" -> "Работа с апплетом…"
      else -> "Агент работает: $action"
    }

  private suspend fun handleActionInternal(
    context: Context,
    action: String,
    parameters: String,
    requestPermission: suspend (String) -> Boolean,
    dataStoreRepository: com.google.ai.edge.gallery.data.DataStoreRepository? = null,
    actionChannel: kotlinx.coroutines.channels.SendChannel<com.google.ai.edge.gallery.tools.ToolAction>? = null,
  ): String {
    return when (IntentAction.from(action)) {
      IntentAction.SEND_EMAIL -> {
        try {
          val moshi = Moshi.Builder().build()
          val jsonAdapter = moshi.adapter(SendEmailParams::class.java)
          val params = jsonAdapter.fromJson(parameters)
          if (params != null) {
            val intent =
              Intent(Intent.ACTION_SEND).apply {
                data = "mailto:".toUri()
                type = "text/plain"
                putExtra(Intent.EXTRA_EMAIL, arrayOf(params.extra_email))
                putExtra(Intent.EXTRA_SUBJECT, params.extra_subject)
                putExtra(Intent.EXTRA_TEXT, params.extra_text)
              }
            context.startActivity(intent)
            "succeeded"
          } else {
            Log.e(TAG, "Failed to parse send_email parameters: $parameters")
            "failed"
          }
        } catch (e: Exception) {
          Log.e(TAG, "Failed to parse send_email parameters: $parameters", e)
          "failed"
        }
      }
      IntentAction.SEND_SMS -> {
        try {
          val moshi = Moshi.Builder().build()
          val jsonAdapter = moshi.adapter(SendSmsParams::class.java)
          val params = jsonAdapter.fromJson(parameters)
          if (params != null) {
            val uri = "smsto:${params.phone_number}".toUri()
            val intent = Intent(Intent.ACTION_SENDTO, uri)
            intent.putExtra("sms_body", params.sms_body)
            context.startActivity(intent)
            "succeeded"
          } else {
            Log.e(TAG, "Failed to parse send_sms parameters: $parameters")
            "failed"
          }
        } catch (e: Exception) {
          Log.e(TAG, "Failed to parse send_sms parameters: $parameters", e)
          "failed"
        }
      }
      IntentAction.CREATE_CALENDAR_EVENT -> {
        try {
          val moshi = Moshi.Builder().build()
          val jsonAdapter = moshi.adapter(CreateCalendarEventParams::class.java)
          val params = jsonAdapter.fromJson(parameters)
          if (params != null) {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.getDefault())
            val beginTimeMillis = format.parse(params.begin_time)?.time ?: 0L
            val endTimeMillis = format.parse(params.end_time)?.time ?: 0L
            val intent =
              Intent(Intent.ACTION_INSERT).apply {
                data = Events.CONTENT_URI
                putExtra(Events.TITLE, params.title)
                putExtra(Events.DESCRIPTION, params.description)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginTimeMillis)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endTimeMillis)
              }
            context.startActivity(intent)
            "succeeded"
          } else {
            Log.e(TAG, "Failed to parse create_calendar_event parameters: $parameters")
            "failed"
          }
        } catch (e: Exception) {
          Log.e(TAG, "Failed to parse create_calendar_event parameters: $parameters", e)
          "failed"
        }
      }
      IntentAction.READ_CALENDAR_EVENTS -> {
        readCalendarEvents(context, parameters, requestPermission)
      }
      IntentAction.GET_CURRENT_DATE_AND_TIME -> {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss EEEE", Locale.getDefault())
        val currentDateAndTime = sdf.format(Date())
        Log.d(
          TAG,
          "get_current_date_and_time via handleAction. Current date and time: $currentDateAndTime",
        )
        currentDateAndTime
      }
      IntentAction.SCHEDULE_NOTIFICATION -> {
        scheduleNotification(context, parameters)
      }
      IntentAction.RECENT_ACTIONS -> ScheduleIntents.recentActions(context, parameters)
      IntentAction.LIST_SCHEDULED_NOTIFICATIONS -> ScheduleIntents.list(context)
      IntentAction.CANCEL_SCHEDULED_NOTIFICATION -> ScheduleIntents.cancel(context, parameters)
      IntentAction.READ_FILE -> FileSystemHandler.readFile(context, parameters, dataStoreRepository)
      IntentAction.WRITE_FILE -> FileSystemHandler.writeFile(context, parameters, dataStoreRepository)
      IntentAction.LIST_FILES -> FileSystemHandler.listFiles(context, parameters, dataStoreRepository)
      IntentAction.SEARCH_FILES -> FileSearchHandler.searchFiles(context, parameters, dataStoreRepository)
      IntentAction.FIND_DUPLICATES ->
        FileDuplicateHandler.findDuplicates(context, parameters, dataStoreRepository)
      IntentAction.DELETE_FILE -> FileSystemHandler.deleteFile(context, parameters)
      IntentAction.MKDIR -> FileStructureHandler.makeDirectory(context, parameters)
      IntentAction.MOVE_FILE -> FileStructureHandler.moveFile(context, parameters)
      IntentAction.MOVE_FILES -> FileStructureHandler.moveFiles(context, parameters)
      IntentAction.ORGANIZE_FILES -> FileCategorizationIntent.organize(context, parameters)
      IntentAction.PICK_FILE -> SafIntentHandler.pickFile(context, parameters, actionChannel)
      IntentAction.IMPORT_DEVICE_FILE ->
        SafIntentHandler.importDeviceFile(context, parameters)
      IntentAction.EXPORT_FILE ->
        SafIntentHandler.exportFile(context, parameters, dataStoreRepository, actionChannel)
      IntentAction.CHOOSE_SAVE_DIRECTORY -> SafIntentHandler.chooseSaveDirectory(actionChannel)
      IntentAction.LIST_SAVE_DIRECTORIES ->
        SafIntentHandler.listSaveDirectories(context, dataStoreRepository)
      IntentAction.STORAGE_STATUS -> SafIntentHandler.storageStatus(context, dataStoreRepository)
      IntentAction.REQUEST_ALL_FILES_ACCESS -> SafIntentHandler.requestAllFilesAccess(actionChannel)
      IntentAction.NAVIGATE_TO -> AppControlHandler.navigateTo(context, parameters)
      IntentAction.OPEN_APP -> AppControlHandler.openApp(context, parameters)
      IntentAction.DIAL_PHONE -> AppControlHandler.dialPhone(context, parameters)
      IntentAction.OPEN_URL -> AppControlHandler.openUrl(context, parameters)
      IntentAction.SEARCH_WEB -> AppControlHandler.searchWeb(context, parameters)
      IntentAction.PLAY_MEDIA -> AppControlHandler.playMedia(context, parameters)
      IntentAction.SET_VOLUME -> AppControlHandler.setVolume(context, parameters)
      IntentAction.RUN_APPLET -> AppletBridge.runApplet(context, parameters)
      IntentAction.LIST_APPLETS -> AppletBridge.listApplets(context)
      IntentAction.APPLET_INFO -> AppletBridge.appletInfo(context)
      IntentAction.LIST_SKILLS -> SkillAuthorIntents.list(context)
      IntentAction.SAVE_SKILL -> SkillAuthorIntents.save(context, parameters)
      IntentAction.ROLLBACK_SKILL -> SkillAuthorIntents.rollback(context, parameters)
      IntentAction.IMPROVEMENT_STATUS -> SelfImprovementManager.status(context)
      IntentAction.COMMIT_IMPROVEMENT -> SelfImprovementManager.commit(context, "manual commit")
      IntentAction.ROLLBACK_IMPROVEMENT ->
        SelfImprovementManager.rollback(context, "manual rollback")
      IntentAction.PYTHON_INFO -> PythonIntents.info(context, actionChannel)
      IntentAction.PYTHON_RUN -> PythonIntents.run(context, parameters, actionChannel)
      IntentAction.PYTHON_PIP -> PythonIntents.pip(context, parameters, actionChannel)
      IntentAction.DESCRIBE_PHOTO -> PhotoIntents.describePhoto(context, parameters)
      IntentAction.MEDIA_LIBRARY -> MediaRagIntents.library(context, parameters, requestPermission)
      IntentAction.MEDIA_INDEX -> MediaRagIntents.index(context, parameters, requestPermission)
      IntentAction.MEDIA_INDEX_STATUS -> MediaRagIntents.indexStatus()
      IntentAction.MEDIA_INDEX_STOP -> MediaRagIntents.indexStop(context)
      IntentAction.MEDIA_SEARCH -> MediaRagIntents.search(context, parameters)
      IntentAction.MEDIA_TAG -> MediaRagIntents.tag(context, parameters)
      IntentAction.MEDIA_AUTO_TAG -> MediaRagIntents.autoTag(context, parameters, requestPermission)
      IntentAction.MEDIA_LIST -> MediaRagIntents.list(context, parameters)
      IntentAction.FACE_INDEX -> FaceIntents.index(context, parameters, requestPermission)
      IntentAction.FACE_INDEX_STATUS -> FaceIntents.indexStatus()
      IntentAction.FACE_INDEX_STOP -> FaceIntents.indexStop(context)
      IntentAction.FACE_COLLECTIONS -> FaceIntents.collections(context, parameters)
      IntentAction.FACE_COLLECTION -> FaceIntents.collection(context, parameters)
      IntentAction.FACE_RENAME -> FaceIntents.rename(context, parameters)
      IntentAction.FACE_MERGE -> FaceIntents.merge(context, parameters)
      IntentAction.FACE_HIDE -> FaceIntents.hide(context, parameters)
      IntentAction.FACE_MOVE -> FaceIntents.move(context, parameters)
      IntentAction.TEXT_LIBRARY -> TextRagIntents.library(context, parameters)
      IntentAction.TEXT_INDEX -> TextRagIntents.index(context, parameters)
      IntentAction.TEXT_INDEX_STATUS -> TextRagIntents.indexStatus()
      IntentAction.TEXT_INDEX_STOP -> TextRagIntents.indexStop(context)
      IntentAction.TEXT_SEARCH -> TextRagIntents.search(context, parameters)
      IntentAction.TEXT_NOTE -> TextRagIntents.note(context, parameters)
      IntentAction.TEXT_TAG -> TextRagIntents.tag(context, parameters)
      IntentAction.TEXT_LIST -> TextRagIntents.list(context, parameters)
      IntentAction.TEXT_GET -> TextRagIntents.get(context, parameters)
      IntentAction.INSTALL_APPLET -> AppletBridge.installApplet(context, parameters)
      IntentAction.SCHEDULE_APPLET -> AppletBridge.scheduleApplet(context, parameters)
      null -> "failed"
    }
  }

  suspend fun readCalendarEvents(
    context: Context,
    parameters: String,
    requestPermission: suspend (String) -> Boolean,
  ): String {
    if (
      checkSelfPermission(context, Manifest.permission.READ_CALENDAR) !=
        PackageManager.PERMISSION_GRANTED
    ) {
      val granted = requestPermission(Manifest.permission.READ_CALENDAR)
      if (!granted) {
        Log.e(TAG, "READ_CALENDAR permission denied by user")
        return "failed: READ_CALENDAR permission denied by user"
      }
    }

    try {
      val moshi = Moshi.Builder().build()
      val jsonAdapter = moshi.adapter(ReadCalendarEventsParams::class.java)
      val params = jsonAdapter.fromJson(parameters)
      if (params != null) {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val dateObj = format.parse(params.date)
        if (dateObj != null) {
          val cal =
            Calendar.getInstance().apply {
              timeInMillis = dateObj.time
              set(Calendar.HOUR_OF_DAY, 0)
              set(Calendar.MINUTE, 0)
              set(Calendar.SECOND, 0)
              set(Calendar.MILLISECOND, 0)
            }
          val startOfDayMillis = cal.timeInMillis

          cal.apply {
            add(Calendar.DAY_OF_MONTH, 1)
            add(Calendar.MILLISECOND, -1)
          }
          val endOfDayMillis = cal.timeInMillis

          val projection =
            arrayOf(Instances.TITLE, Instances.DESCRIPTION, Instances.BEGIN, Instances.END)

          val builder = Instances.CONTENT_URI.buildUpon()
          ContentUris.appendId(builder, startOfDayMillis)
          ContentUris.appendId(builder, endOfDayMillis)

          val cursor =
            context.contentResolver.query(
              builder.build(),
              projection,
              null,
              null,
              "${Instances.BEGIN} ASC",
            )

          val eventsList = mutableListOf<CalendarEventDto>()
          cursor?.use { c ->
            val titleIdx = c.getColumnIndex(Instances.TITLE)
            val descIdx = c.getColumnIndex(Instances.DESCRIPTION)
            val startIdx = c.getColumnIndex(Instances.BEGIN)
            val endIdx = c.getColumnIndex(Instances.END)
            val timeFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.getDefault())
            while (c.moveToNext()) {
              val title = if (titleIdx >= 0) c.getString(titleIdx) ?: "" else ""
              val desc = if (descIdx >= 0) c.getString(descIdx) ?: "" else ""
              val start = if (startIdx >= 0) c.getLong(startIdx) else 0L
              val end = if (endIdx >= 0) c.getLong(endIdx) else 0L
              eventsList.add(
                CalendarEventDto(
                  title = title,
                  description = desc,
                  begin_time = if (start > 0) timeFormat.format(Date(start)) else "",
                  end_time = if (end > 0) timeFormat.format(Date(end)) else "",
                )
              )
            }
          }
          val responseAdapter = moshi.adapter(ReadCalendarEventsResponse::class.java)
          return responseAdapter.toJson(ReadCalendarEventsResponse(eventsList))
        } else {
          Log.e(TAG, "Failed to parse read_calendar_events date: ${params.date}")
          return "failed"
        }
      } else {
        Log.e(TAG, "Failed to parse read_calendar_events parameters: $parameters")
        return "failed"
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed to read calendar events: $parameters", e)
      return "failed: ${e.message}"
    }
  }

  fun scheduleNotification(context: Context, parameters: String): String {
    try {
      val moshi = Moshi.Builder().build()
      val jsonAdapter = moshi.adapter(ScheduleNotificationParams::class.java)
      val params = jsonAdapter.fromJson(parameters)
      if (params != null) {
        val notificationProtoBuilder =
          ScheduledNotification.newBuilder()
            .setId(UUID.randomUUID().toString())
            .setTitle(params.title)
            .setMessage(params.message)
            .setHour(params.hour)
            .setMinute(params.minute)
            .setChannelId("agent_skill_tasks_channel")
            .setChannelName("Agent Skill Task")
        if (params.deeplink != null) {
          notificationProtoBuilder.setDeeplink(params.deeplink)
        } else if (params.task_id != null && params.model_name != null) {
          val uri =
            "com.google.ai.edge.gallery://model/${params.task_id}/${params.model_name}"
              .toUri()
              .buildUpon()
              .appendQueryParameter("query", params.message)
              .build()
              .toString()
          Log.d(TAG, "Setting constructed deeplink to: $uri")
          notificationProtoBuilder.setDeeplink(uri)
        } else if (params.task_id != null) {
          val uri =
            "com.google.ai.edge.gallery://${params.task_id}/"
              .toUri()
              .buildUpon()
              .appendQueryParameter("query", params.message)
              .build()
              .toString()
          Log.d(TAG, "Setting constructed deeplink to: $uri")
          notificationProtoBuilder.setDeeplink(uri)
        } else {
          val fallbackUri =
            "com.google.ai.edge.gallery://llm_agent_chat/"
              .toUri()
              .buildUpon()
              .appendQueryParameter("query", params.message)
              .build()
              .toString()
          Log.d(TAG, "Setting fallback deeplink to: $fallbackUri")
          notificationProtoBuilder.setDeeplink(fallbackUri)
        }
        if (params.year != null) {
          notificationProtoBuilder.setYear(params.year)
        }
        if (params.month != null) {
          notificationProtoBuilder.setMonth(params.month)
        }
        if (params.day != null) {
          notificationProtoBuilder.setDay(params.day)
        }
        if (params.repeat_daily != null) {
          notificationProtoBuilder.setRepeatDaily(params.repeat_daily)
        }

        val entryPoint =
          EntryPointAccessors.fromApplication(
            context.applicationContext,
            NotificationScheduleManagerEntryPoint::class.java,
          )
        val success =
          entryPoint
            .notificationScheduleManager()
            .scheduleNotification(notificationProtoBuilder.build())
        if (!success) {
          return "failed"
        }
        return "succeeded"
      } else {
        Log.e(TAG, "Failed to parse schedule_notification parameters: $parameters")
        return "failed"
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed to parse schedule_notification parameters: $parameters", e)
      return "failed"
    }
  }
}
