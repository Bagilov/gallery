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

package com.google.ai.edge.gallery.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Foreground service that keeps the AI Agent process alive while a long-running operation is in
 * progress (agent turn, media RAG indexing/auto-tagging, local model inference, long intents), so
 * ColorOS / the low-memory killer does not stop it when the app goes to the background. Shows a
 * low-importance persistent notification with the current task label.
 */
class AgentBackgroundService : Service() {
  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val label = intent?.getStringExtra(EXTRA_LABEL).orEmpty().ifBlank { "Агент работает…" }
    try {
      startForeground(NOTIFICATION_ID, buildNotification(label), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    } catch (e: Exception) {
      Log.w(TAG, "startForeground failed: ${e.message}")
    }
    return START_NOT_STICKY
  }

  private fun buildNotification(label: String): Notification {
    val manager = getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "Agent background work", NotificationManager.IMPORTANCE_LOW)
    )
    return Notification.Builder(this, CHANNEL_ID)
      .setContentTitle("AI Agent")
      .setContentText(label)
      .setSmallIcon(android.R.drawable.ic_dialog_info)
      .setOngoing(true)
      .build()
  }

  companion object {
    private const val TAG = "AGAgentBackground"
    const val EXTRA_LABEL = "label"
    private const val CHANNEL_ID = "agent_background"
    private const val NOTIFICATION_ID = 7301
  }
}

/**
 * Reference-counted controller for [AgentBackgroundService]: operations call [start] with a stable
 * tag and [stop] in `finally`; the service stops when no active tags remain.
 */
object AgentBackground {
  private val lock = Any()
  private val activeTags = mutableSetOf<String>()
  private var serviceStarted = false

  /** Keeps the process in the foreground while [tag] is running (idempotent per tag). */
  fun start(context: Context, tag: String, label: String = "Агент работает…") {
    val shouldStart =
      synchronized(lock) {
        activeTags.add(tag)
        if (serviceStarted) {
          false
        } else {
          serviceStarted = true
          true
        }
      }
    if (!shouldStart) return
    runCatching {
      val intent =
        Intent(context.applicationContext, AgentBackgroundService::class.java)
          .putExtra(AgentBackgroundService.EXTRA_LABEL, label)
      ContextCompat.startForegroundService(context.applicationContext, intent)
    }.onFailure {
      synchronized(lock) {
        serviceStarted = false
        activeTags.clear()
      }
    }
  }

  /** Releases [tag]; stops the foreground service when it was the last active operation. */
  fun stop(context: Context, tag: String) {
    val shouldStop =
      synchronized(lock) {
        activeTags.remove(tag)
        if (activeTags.isEmpty() && serviceStarted) {
          serviceStarted = false
          true
        } else {
          false
        }
      }
    if (!shouldStop) return
    runCatching {
      context.applicationContext.stopService(
        Intent(context.applicationContext, AgentBackgroundService::class.java)
      )
    }
  }
}
