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

import android.R as AndroidR
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Process
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.intents.BatchMoveFailure
import com.google.ai.edge.gallery.intents.BatchMoveResult
import com.google.ai.edge.gallery.intents.SharedStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Separate background process that prepares and applies a file categorization using the free
 * on-device model (Gemma), not the paid API. It lists a source folder in shared storage, builds a
 * [CategorizationPlan] (rules first, then batched local-model inference with optional content
 * inspection), and moves files into category folders with one batch move per category. Runs as a
 * foreground [CoroutineWorker] via [WorkManager] so it survives leaving the screen.
 */
class FileCategorizationWorker
@JvmOverloads
constructor(
  context: Context,
  params: WorkerParameters,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : CoroutineWorker(context, params) {

  private val notificationManager =
    context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
  private val notificationId: Int = params.id.hashCode()

  init {
    val channel =
      NotificationChannel(
          FOREGROUND_NOTIFICATION_CHANNEL_ID,
          applicationContext.getString(R.string.filecategorizer_notification_channel_name),
          NotificationManager.IMPORTANCE_LOW,
        )
        .apply {
          description =
            applicationContext.getString(R.string.filecategorizer_notification_channel_desc)
        }
    notificationManager.createNotificationChannel(channel)
  }

  override suspend fun doWork(): Result =
    withContext(ioDispatcher) {
      try {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
      } catch (e: Exception) {
        Log.w(TAG, "Failed to set background thread priority", e)
      }
      val sourceDir = inputData.getString(KEY_SOURCE_DIR) ?: DEFAULT_SOURCE_DIR
      if (!SharedStorage.isGranted()) {
        return@withContext Result.failure(workDataOf(KEY_ERROR to "all files access is not granted"))
      }
      val entries =
        try {
          SharedStorage.list(sourceDir)
        } catch (e: Exception) {
          return@withContext Result.failure(
            workDataOf(KEY_ERROR to (e.message ?: "cannot list $sourceDir"))
          )
        }
      val candidates =
        entries.filter { !it.isDirectory }.map { FileCandidate(it.path, it.name, it.sizeBytes) }
      if (candidates.isEmpty()) {
        return@withContext Result.success(workDataOf(KEY_SUMMARY to "no files in $sourceDir"))
      }

      safeSetForeground(applicationContext.getString(R.string.filecategorizer_preparing))
      val model = LocalGemmaModelSource.findDownloadedLlm(applicationContext)
      val classifier = model?.let { LocalGemmaFileClassifier(applicationContext, it) }
      val inspector = ContentInspector { path -> readSnippet(path) }
      val plan =
        try {
          FileCategorizer(classifier, inspector).categorize(candidates)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.e(TAG, "Categorization failed", e)
          return@withContext Result.failure(workDataOf(KEY_ERROR to (e.message ?: "categorization failed")))
        } finally {
          classifier?.release()
        }

      safeSetForeground(applicationContext.getString(R.string.filecategorizer_moving))
      var moved = 0
      var failed = 0
      var skipped = 0
      for ((category, paths) in plan.byCategory()) {
        try {
          SharedStorage.mkdir(category.folderName)
        } catch (e: Exception) {
          Log.w(TAG, "Could not create folder ${category.folderName}", e)
        }
        val result =
          try {
            SharedStorage.moveBatch(paths, category.folderName)
          } catch (e: Exception) {
            BatchMoveResult(emptyList(), paths.map { BatchMoveFailure(it, e.message ?: "move failed") })
          }
        moved += result.moved.size
        failed += result.failures.size
        skipped += result.skipped.size
      }
      val engine = if (model != null) "on-device ${model.name}" else "rules only (no local model)"
      val summary =
        "organized $moved of ${candidates.size} files from $sourceDir using $engine; " +
          "$skipped skipped (already exist); $failed failed"
      Log.i(TAG, summary)
      Result.success(
        workDataOf(
          KEY_SUMMARY to summary,
          KEY_MOVED to moved,
          KEY_FAILED to failed,
          KEY_SKIPPED to skipped,
        )
      )
    }

  private fun readSnippet(path: String): String? =
    try {
      val file = SharedStorage.resolve(path)
      if (!file.isFile || file.length() > MAX_INSPECT_BYTES) null
      else file.readText().take(SNIPPET_CHARS)
    } catch (e: Exception) {
      null
    }

  private suspend fun safeSetForeground(contentText: String) {
    try {
      setForeground(createForegroundInfo(contentText))
    } catch (e: Exception) {
      Log.w(TAG, "Could not set foreground notification", e)
    }
  }

  private fun createForegroundInfo(contentText: String): ForegroundInfo {
    val notification =
      NotificationCompat.Builder(applicationContext, FOREGROUND_NOTIFICATION_CHANNEL_ID)
        .setContentTitle(applicationContext.getString(R.string.filecategorizer_notification_title))
        .setContentText(contentText)
        .setSmallIcon(AndroidR.drawable.ic_dialog_info)
        .setOngoing(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .build()
    return ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
  }

  companion object {
    private const val TAG = "FileCategorizationWork"
    const val KEY_SOURCE_DIR = "key_file_categorizer_source_dir"
    const val KEY_SUMMARY = "key_file_categorizer_summary"
    const val KEY_ERROR = "key_file_categorizer_error"
    const val KEY_MOVED = "key_file_categorizer_moved"
    const val KEY_FAILED = "key_file_categorizer_failed"
    const val KEY_SKIPPED = "key_file_categorizer_skipped"
    const val DEFAULT_SOURCE_DIR = "Download"
    private const val FOREGROUND_NOTIFICATION_CHANNEL_ID = "file_categorizer_foreground"
    private const val UNIQUE_WORK_NAME = "file_categorization_work"
    private const val MAX_INSPECT_BYTES = 65_536L
    private const val SNIPPET_CHARS = 200

    /** Enqueues the free on-device categorization of [sourceDir]; keeps any run already queued. */
    fun enqueue(context: Context, sourceDir: String = DEFAULT_SOURCE_DIR) {
      val request =
        OneTimeWorkRequestBuilder<FileCategorizationWorker>()
          .setInputData(workDataOf(KEY_SOURCE_DIR to sourceDir))
          .addTag(UNIQUE_WORK_NAME)
          .build()
      WorkManager.getInstance(context)
        .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    /** Cancels a queued or running categorization. */
    fun cancel(context: Context) {
      try {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
      } catch (e: IllegalStateException) {
        // WorkManager may not be initialized in certain test environments.
      }
    }
  }
}