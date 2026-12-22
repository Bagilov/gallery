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

package com.google.ai.edge.gallery.tools.openai

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Receives the result [PendingIntent] Termux sends after a background `RUN_COMMAND` finishes.
 *
 * Termux delivers a bundle under the `result` extra holding stdout/stderr/exit code/error message.
 * This service extracts it and completes the deferred registered by [TermuxPythonRunner] for the
 * matching execution id, then stops itself. It is not exported and only handles our own results.
 */
class TermuxResultService : Service() {
  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val id = intent?.getIntExtra(TermuxPythonRunner.EXTRA_EXECUTION_ID, -1) ?: -1
    val deferred = TermuxPythonRunner.pending.remove(id)
    if (deferred != null) {
      val bundle = intent?.getBundleExtra(TermuxPythonRunner.RESULT_BUNDLE)
      val result =
        if (bundle == null) {
          TermuxResult(errmsg = "Termux returned no result bundle")
        } else {
          TermuxResult(
            stdout = bundle.getString(TermuxPythonRunner.RESULT_STDOUT, ""),
            stderr = bundle.getString(TermuxPythonRunner.RESULT_STDERR, ""),
            exitCode = bundle.getInt(TermuxPythonRunner.RESULT_EXIT_CODE, -1),
            errmsg = bundle.getString(TermuxPythonRunner.RESULT_ERRMSG, ""),
          )
        }
      deferred.complete(result)
    }
    stopSelfResult(startId)
    return START_NOT_STICKY
  }
}
