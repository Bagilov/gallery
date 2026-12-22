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
import android.os.Environment
import android.os.Process
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.ai.edge.gallery.intents.FileSystemHandler
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Background worker that keeps the on-device vector index in sync with the device's text files.
 *
 * Runs incrementally (only changed files are re-embedded) through [FileIndexer], using the
 * governor-throttled [MultithreadedEmbedder]. Scheduled periodically with battery/storage
 * constraints, and also runnable on demand via [indexNow].
 */
class FileIndexingWorker(context: Context, params: WorkerParameters) :
  CoroutineWorker(context, params) {

  override suspend fun doWork(): Result =
    withContext(Dispatchers.IO) {
      try {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
      } catch (t: Throwable) {
        Log.w(TAG, "Could not lower worker thread priority", t)
      }
      val embedder = MultithreadedEmbedder(applicationContext)
      val index = ObjectBoxVectorIndex(applicationContext)
      try {
        val indexer = FileIndexer(index, embedder::embedBatch, roots(applicationContext))
        val stats = indexer.runPass()
        Log.i(TAG, "Indexing pass: $stats")
        Result.success(
          workDataOf(
            KEY_SCANNED to stats.scanned,
            KEY_INDEXED to stats.indexed,
            KEY_SKIPPED to stats.skipped,
            KEY_REMOVED to stats.removed,
            KEY_CHUNKS to stats.chunks,
          )
        )
      } catch (t: Throwable) {
        Log.e(TAG, "Indexing pass failed", t)
        if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
      } finally {
        embedder.close()
        index.close()
      }
    }

  companion object {
    private const val TAG = "AGFileIndexingWorker"
    private const val PERIODIC_WORK_NAME = "vector-file-indexing-periodic"
    private const val ON_DEMAND_WORK_NAME = "vector-file-indexing-now"
    private const val MAX_RETRIES = 3
    private const val PERIOD_HOURS = 6L

    const val KEY_SCANNED = "scanned"
    const val KEY_INDEXED = "indexed"
    const val KEY_SKIPPED = "skipped"
    const val KEY_REMOVED = "removed"
    const val KEY_CHUNKS = "chunks"

    /** Roots to index: the agent sandbox, plus shared Documents/Download when all-files access is granted. */
    fun roots(context: Context): List<File> {
      val roots = mutableListOf(FileSystemHandler.rootDir(context))
      if (Environment.isExternalStorageManager()) {
        val external = Environment.getExternalStorageDirectory()
        roots.add(File(external, "Documents"))
        roots.add(File(external, "Download"))
      }
      return roots
    }

    private fun constraints(): Constraints =
      Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()

    /** Enqueues the recurring background indexing pass (kept if already scheduled). */
    fun schedulePeriodic(context: Context) {
      val request =
        PeriodicWorkRequestBuilder<FileIndexingWorker>(PERIOD_HOURS, TimeUnit.HOURS)
          .setConstraints(constraints())
          .build()
      WorkManager.getInstance(context)
        .enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Enqueues an immediate indexing pass, replacing any pending on-demand run. */
    fun indexNow(context: Context) {
      val request =
        OneTimeWorkRequestBuilder<FileIndexingWorker>().setConstraints(constraints()).build()
      WorkManager.getInstance(context)
        .enqueueUniqueWork(ON_DEMAND_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    /** Cancels both the periodic and on-demand indexing work. */
    fun cancel(context: Context) {
      val manager = WorkManager.getInstance(context)
      manager.cancelUniqueWork(PERIODIC_WORK_NAME)
      manager.cancelUniqueWork(ON_DEMAND_WORK_NAME)
    }
  }
}
