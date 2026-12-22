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
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Result of a headless call into the Applet runtime. */
data class AppletCallResult(
  val ok: Boolean,
  val lines: List<String>,
  val error: String?,
  /** Runtime job id when the call ran through the job API (correlation / audit). */
  val jobId: String? = null,
  /** Caller-generated request id passed to the runtime (`submit.request_id`). */
  val requestId: String? = null,
)

/** Job state returned by the Runtime API v1 (`submit` / `job` / `cancel`). */
data class AppletJobStatus(
  val jobId: String,
  val requestId: String,
  val operation: String,
  val applet: String,
  val command: String,
  val status: String,
  val lines: List<String>,
  val error: String?,
) {
  val terminal: Boolean
    get() = status in TERMINAL_STATUSES

  companion object {
    val TERMINAL_STATUSES: Set<String> =
      setOf("succeeded", "failed", "cancelled", "timed_out")
  }
}

/** A pending headless applet schedule stored in the Applet runtime. */
data class AppletSchedule(val id: String, val title: String, val line: String)

/** Result of scheduling (or rejecting) a headless applet run. */
data class AppletScheduleResult(val ok: Boolean, val scheduleId: String?, val error: String?)

/** Capability discovery returned by `runtime_info`. */
data class AppletRuntimeInfo(
  val apiVersion: Int,
  val runtimeVersion: String,
  val capabilities: List<String>,
  val features: List<String>,
)

/**
 * Headless client for the Applet runtime API exposed by `tech.bagilov.applet` through the
 * ContentProvider `content://tech.bagilov.applet.catalog`:
 * - `query` lists installed applets (see [AppletCatalogClient]);
 * - API v1 jobs: `submit` (`run` | `install` | `remove`) → job id, `job` → state, `cancel`;
 * - `runtime_info` → versions/capabilities/limits/features;
 * - legacy v0 synchronous `run` / `install` as a fallback for older runtimes.
 *
 * All calls return null when the Applet app is not installed or lacks the method, so callers can
 * fall back to the UI deep link.
 */
object AppletApi {
  private val URI: Uri = Uri.parse("content://tech.bagilov.applet.catalog/applets")
  private const val APPLET_PACKAGE = "tech.bagilov.applet"
  private const val WAKE_SERVICE = "tech.bagilov.applet.AppletWakeService"
  private const val POLL_INTERVAL_MS = 120L
  private const val RUN_TIMEOUT_MS = 68_000L
  private const val INSTALL_TIMEOUT_MS = 25_000L
  private const val WAKE_RETRY_MS = 350L
  private val wakeLock = Any()
  @Volatile private var lastWakeAt = 0L

  /** Last wake attempt error, surfaced in "unavailable" messages for diagnostics. */
  @Volatile var lastWakeError: String? = null
    private set

  /**
   * Starts the Applet runtime process via its exported wake service. Needed on OEMs (e.g. ColorOS
   * OplusAppStartupManager) that block starting an app's process from a ContentProvider call when
   * the app is killed. Returns true when a wake was attempted recently.
   */
  suspend fun wake(context: Context): Boolean {
    val now = SystemClock.elapsedRealtime()
    val shouldStart =
      synchronized(wakeLock) {
        if (now - lastWakeAt < 2_000L) {
          false
        } else {
          lastWakeAt = now
          true
        }
      }
    if (!shouldStart) return true
    val started =
      withContext(Dispatchers.IO) {
        try {
          context.startForegroundService(Intent().setClassName(APPLET_PACKAGE, WAKE_SERVICE)) != null
        } catch (e: Exception) {
          false
        }
      }
    if (started) {
      lastWakeError = null
      return true
    }
    // Fallback: after a fresh install/update Android marks the package stopped, so services and
    // providers cannot be started from another app. Bringing its launcher activity up once clears
    // that state.
    val launched =
      withContext(Dispatchers.IO) {
        try {
          val launch = context.packageManager.getLaunchIntentForPackage(APPLET_PACKAGE)
          if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            true
          } else {
            false
          }
        } catch (e: Exception) {
          lastWakeError = "${e.javaClass.simpleName}: ${e.message}"
          false
        }
      }
    if (launched) {
      lastWakeError = null
      return true
    }
    if (lastWakeError == null) lastWakeError = "wake service not started"
    return false
  }

  /** Runs applet [name]'s [command] headlessly; null when the headless API is unavailable. */
  suspend fun run(
    context: Context,
    name: String,
    command: String,
    vars: Map<String, String> = emptyMap(),
  ): AppletCallResult? {
    val extras =
      Bundle().apply {
        putString("name", name)
        putString("command", command)
        if (vars.isNotEmpty()) {
          putBundle(
            "vars",
            Bundle().apply { vars.forEach { (key, value) -> putString(key, value) } },
          )
        }
      }
    return submitAndAwait(context, "run", extras, RUN_TIMEOUT_MS)
      ?: legacyCall(context, "run", extras)
  }

  /** Validates and publishes applet [source] headlessly; null when the API is unavailable. */
  suspend fun install(
    context: Context,
    source: String,
    origin: String = "agent",
  ): AppletCallResult? {
    val extras =
      Bundle().apply {
        putString("source", source)
        putString("origin", origin)
      }
    return submitAndAwait(context, "install", extras, INSTALL_TIMEOUT_MS)
      ?: legacyCall(context, "install", extras)
  }

  /** Removes an installed applet by [name] via the job API; null when the API is unavailable. */
  suspend fun remove(context: Context, name: String): AppletCallResult? {
    val extras = Bundle().apply { putString("name", name) }
    return submitAndAwait(context, "remove", extras, INSTALL_TIMEOUT_MS)
  }

  /** Schedules a headless applet run at [triggerAtMs]; null when the API is unavailable. */
  suspend fun schedule(
    context: Context,
    name: String,
    command: String,
    triggerAtMs: Long,
    title: String,
    message: String = "",
  ): AppletScheduleResult? {
    val extras =
      Bundle().apply {
        putString("name", name)
        putString("command", command)
        putLong("trigger_at_ms", triggerAtMs)
        putString("title", title)
        putString("message", message)
      }
    val out = callRaw(context, "schedule", extras) ?: return null
    return AppletScheduleResult(
      ok = out.getBoolean("ok", false),
      scheduleId = out.getString("schedule_id"),
      error = out.getString("error")?.takeIf { it.isNotEmpty() },
    )
  }

  /** Lists headless applet schedules; null when the API is unavailable. */
  suspend fun listSchedules(context: Context): List<AppletSchedule>? {
    val out = callRaw(context, "list_schedules", Bundle()) ?: return null
    if (!out.getBoolean("ok", false)) return null
    val ids = out.getStringArrayList("ids") ?: emptyList()
    val titles = out.getStringArrayList("titles") ?: emptyList()
    val lines = out.getStringArrayList("lines") ?: emptyList()
    return ids.indices.map { index ->
      AppletSchedule(ids[index], titles.getOrElse(index) { "" }, lines.getOrElse(index) { "" })
    }
  }

  /** Cancels a headless applet schedule; null when the API is unavailable. */
  suspend fun cancelSchedule(context: Context, id: String): Boolean? {
    val out = callRaw(context, "cancel_schedule", Bundle().apply { putString("id", id) }) ?: return null
    return out.getBoolean("ok", false)
  }

  /** Reads runtime versions, capabilities, limits and features; null when unavailable. */
  suspend fun runtimeInfo(context: Context): AppletRuntimeInfo? {
    val out = callRaw(context, "runtime_info", Bundle()) ?: return null
    if (!out.getBoolean("ok", false)) return null
    return AppletRuntimeInfo(
      apiVersion = out.getInt("api_version", 0),
      runtimeVersion = out.getString("runtime_version").orEmpty(),
      capabilities = out.getStringArrayList("capabilities") ?: emptyList(),
      features = out.getStringArrayList("features") ?: emptyList(),
    )
  }

  private suspend fun submitAndAwait(
    context: Context,
    operation: String,
    extras: Bundle,
    timeoutMs: Long,
  ): AppletCallResult? {
    val submitExtras =
      Bundle(extras).apply {
        putString("operation", operation)
        putString("request_id", UUID.randomUUID().toString())
      }
    val out = submit(context, submitExtras) ?: return null
    if (!out.getBoolean("ok", false)) {
      return AppletCallResult(
        ok = false,
        lines = emptyList(),
        error = out.getString("error") ?: "submit failed",
      )
    }
    val initial =
      AppletJobStatus(
        jobId = out.getString("job_id").orEmpty(),
        requestId = out.getString("request_id").orEmpty(),
        operation = operation,
        applet = submitExtras.getString("name").orEmpty(),
        command = submitExtras.getString("command").orEmpty(),
        status = out.getString("status") ?: "queued",
        lines = emptyList(),
        error = null,
      )
    return awaitJob(context, initial, timeoutMs)
  }

  private suspend fun submit(context: Context, extras: Bundle): Bundle? =
    callRaw(context, "submit", extras)

  private suspend fun awaitJob(
    context: Context,
    initial: AppletJobStatus,
    timeoutMs: Long,
  ): AppletCallResult {
    var current = initial
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    while (!current.terminal) {
      if (SystemClock.elapsedRealtime() > deadline) {
        cancel(context, current.jobId)
        return AppletCallResult(
          false,
          current.lines,
          "timeout waiting for job ${current.jobId}",
          current.jobId,
          current.requestId,
        )
      }
      delay(POLL_INTERVAL_MS)
      current = job(context, current.jobId)
        ?: return AppletCallResult(
          false,
          current.lines,
          "job ${current.jobId} unavailable",
          current.jobId,
          current.requestId,
        )
    }
    return when (current.status) {
      "succeeded" -> AppletCallResult(true, current.lines, null, current.jobId, current.requestId)
      "cancelled" ->
        AppletCallResult(false, current.lines, current.error ?: "cancelled", current.jobId, current.requestId)
      else ->
        AppletCallResult(
          false,
          current.lines,
          current.error ?: "job ${current.status}",
          current.jobId,
          current.requestId,
        )
    }
  }

  private suspend fun job(context: Context, jobId: String): AppletJobStatus? {
    val out =
      callRaw(context, "job", Bundle().apply { putString("job_id", jobId) }) ?: return null
    if (!out.getBoolean("ok", false)) return null
    return AppletJobStatus(
      jobId = out.getString("job_id").orEmpty(),
      requestId = out.getString("request_id").orEmpty(),
      operation = out.getString("operation").orEmpty(),
      applet = out.getString("applet").orEmpty(),
      command = out.getString("command").orEmpty(),
      status = out.getString("status") ?: "failed",
      lines = out.getStringArrayList("lines") ?: emptyList(),
      error = out.getString("error")?.takeIf { it.isNotEmpty() },
    )
  }

  private suspend fun cancel(context: Context, jobId: String) {
    callRaw(context, "cancel", Bundle().apply { putString("job_id", jobId) })
  }

  private suspend fun legacyCall(
    context: Context,
    method: String,
    extras: Bundle,
  ): AppletCallResult? {
    val out = callRaw(context, method, extras) ?: return null
    if (!out.containsKey("lines") && !out.containsKey("ok")) return null
    return AppletCallResult(
      ok = out.getBoolean("ok", false),
      lines = out.getStringArrayList("lines") ?: emptyList(),
      error = out.getString("error")?.takeIf { it.isNotEmpty() },
    )
  }

  private suspend fun callRaw(context: Context, method: String, extras: Bundle): Bundle? {
    val first = callOnce(context, method, extras)
    if (first != null) return first
    // Process may have been killed by the OS/OEM: wake the runtime and retry once.
    if (wake(context)) {
      delay(WAKE_RETRY_MS)
      return callOnce(context, method, extras)
    }
    return null
  }

  private suspend fun callOnce(context: Context, method: String, extras: Bundle): Bundle? =
    withContext(Dispatchers.IO) {
      try {
        context.contentResolver.call(URI, method, null, extras)
      } catch (e: Exception) {
        null
      }
    }
}
