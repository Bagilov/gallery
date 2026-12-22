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
import android.util.Log
import androidx.core.net.toUri
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Bridge from the gallery agent to the Applet runtime (`tech.bagilov.applet`). An applet action is
 * addressed by a deep link `applet://run?name=<applet>&command=<command>` that the Applet
 * `AppletUiActivity` opens and auto-runs. [runApplet] launches it now; [scheduleApplet] schedules a
 * notification at now + delay whose tap opens the same link, so "do X via an applet in N minutes"
 * becomes a scheduled applet run. The URI builder and time math are pure and unit-tested.
 */

@JsonClass(generateAdapter = true) data class RunAppletParams(val name: String, val command: String)

@JsonClass(generateAdapter = true)
data class InstallAppletParams(val source: String, val run_command: String = "")

@JsonClass(generateAdapter = true)
data class ScheduleAppletParams(
  val name: String,
  val command: String,
  val delay_minutes: Int,
  val title: String = "Applet task",
  val message: String = "Tap to run the applet",
)

object AppletBridge {
  const val MAX_DELAY_MINUTES = 43_200
  const val MAX_APPLET_SOURCE_CHARS = 65_536
  const val MAX_OUTPUT_CHARS = 4_000
  private const val TAG = "AppletBridge"
  private const val APPLET_PACKAGE = "tech.bagilov.applet"
  private val moshi = Moshi.Builder().build()

  /** Builds the Applet auto-run deep link for [name] and [command]. */
  fun appletRunUri(name: String, command: String): String =
    "applet://run?name=${enc(name)}&command=${enc(command)}"

  /**
   * The wall-clock target for a delay in minutes from [now]. Negative delays clamp to zero and
   * delays above [MAX_DELAY_MINUTES] clamp to that limit. Because the scheduler fires on a whole
   * minute, a target with leftover seconds is rounded up to the next minute so the applet never
   * runs earlier than requested.
   */
  fun targetTime(now: LocalDateTime, delayMinutes: Int): LocalDateTime {
    val raw = now.plusMinutes(delayMinutes.coerceIn(0, MAX_DELAY_MINUTES).toLong())
    val wholeMinute = raw.withSecond(0).withNano(0)
    return if (raw > wholeMinute) wholeMinute.plusMinutes(1) else wholeMinute
  }

  /** Extracts the applet name from the leading `applet <name>` / `module <name>` line of [source]. */
  fun appletNameFromSource(source: String): String? =
    source.lineSequence()
      .map { it.trim() }
      .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
      ?.let { line ->
        val parts = line.split(Regex("\\s+"))
        if (parts.size >= 2 && (parts[0] == "applet" || parts[0] == "module")) parts[1] else null
      }

  /**
   * Validates and publishes applet [source] in the Applet runtime (origin "agent"). Prefers the
   * headless ContentProvider API ([AppletApi.install]); when the Applet app has no headless API it
   * falls back to the `applet://install` deep link that opens the Applet UI. When
   * [InstallAppletParams.run_command] is set, the command is executed right after a headless
   * install and its output is appended to the result.
   */
  suspend fun installApplet(context: Context, parameters: String): String {
    val params =
      parse(InstallAppletParams::class.java, parameters)
        ?: return "failed: invalid install_applet parameters"
    val source = params.source.trim()
    if (source.isEmpty()) return "failed: source is empty"
    if (source.length > MAX_APPLET_SOURCE_CHARS) {
      return "failed: source is too large (${source.length} > $MAX_APPLET_SOURCE_CHARS chars)"
    }
    val name = appletNameFromSource(source)
    val headless = AppletApi.install(context, source, "agent")
    if (headless != null) {
      val base = formatInstallResult(headless)
      val runCommand = params.run_command.trim()
      if (!headless.ok || runCommand.isEmpty()) {
        return "$base\nnote: installed headlessly (no UI opened); use run_applet with the applet name and command to execute it."
      }
      val target = name ?: return "$base\nnote: cannot run '$runCommand' without a parsed applet name."
      val runResult = AppletApi.run(context, target, runCommand)
      return if (runResult != null) {
        "$base\n" + formatRunResult(target, runCommand, runResult)
      } else {
        "$base\nfailed: could not run '$runCommand'"
      }
    }
    return try {
      val intent =
        Intent(Intent.ACTION_VIEW, "applet://install".toUri())
          .putExtra("source", source)
          .putExtra("command", params.run_command.trim())
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      if (context.packageManager.getLaunchIntentForPackage(APPLET_PACKAGE) != null) {
        intent.setPackage(APPLET_PACKAGE)
      }
      context.startActivity(intent)
      val label = name?.let { "applet '$it' " } ?: "applet "
      val run =
        if (params.run_command.isBlank()) "" else " and runs '${params.run_command}'"
      "succeeded: sent ${label}to the Applet runtime for validation and publishing; " +
        "the Applet app opens its UI$run"
    } catch (e: Exception) {
      Log.e(TAG, "install_applet failed", e)
      "failed: ${e.message ?: "Applet runtime not installed"}"
    }
  }

  /** Opens [name] in the Applet UI and auto-runs [command] (explicit UI entry point for the Applets screen). */
  fun runAppletDirect(context: Context, name: String, command: String): String {
    return launchRunUi(context, name, command)
  }

  private fun launchRunUi(context: Context, name: String, command: String): String {
    val uri = appletRunUri(name, command)
    return try {
      val intent = Intent(Intent.ACTION_VIEW, uri.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      if (context.packageManager.getLaunchIntentForPackage(APPLET_PACKAGE) != null) {
        intent.setPackage(APPLET_PACKAGE)
      }
      context.startActivity(intent)
      "succeeded: $uri"
    } catch (e: Exception) {
      Log.e(TAG, "run_applet failed for $uri", e)
      "failed: ${e.message ?: "Applet runtime not installed"}"
    }
  }

  /**
   * Runs applet [name]'s [command] headlessly via [AppletApi] and returns its log output. Falls
   * back to opening the Applet UI deep link when the headless API is unavailable.
   */
  suspend fun runApplet(context: Context, parameters: String): String {
    val params =
      parse(RunAppletParams::class.java, parameters) ?: return "failed: invalid run_applet parameters"
    val name = params.name.trim()
    val command = params.command.trim()
    if (name.isEmpty() || command.isEmpty()) {
      return "failed: name and command are required"
    }
    val headless = AppletApi.run(context, name, command)
    if (headless != null) return formatRunResult(name, command, headless)
    return launchRunUi(context, name, command)
  }

  /** Capability discovery: Applet runtime API/runtime version, primitives, limits and features. */
  suspend fun appletInfo(context: Context): String {
    val info =
      AppletApi.runtimeInfo(context)
        ?: return "failed: Applet runtime is not installed or its headless API is unavailable" +
          (AppletApi.lastWakeError?.let { " ($it)" } ?: "") +
          ". If the Applet app was just installed or updated, open it once so Android allows starting it."
    return buildString {
      append("api_version=${info.apiVersion}")
      append(" | runtime_version=${info.runtimeVersion.ifEmpty { "unknown" }}")
      append(" | features=${info.features.joinToString(",")}")
      append("\ncapabilities=${info.capabilities.joinToString(",")}")
    }
  }

  /** Lists installed applets and their commands from the Applet runtime catalog (headless). */
  suspend fun listApplets(context: Context): String {
    val applets =
      AppletCatalogClient.listAsync(context)
        ?: return "failed: Applet runtime is not installed or unreachable" +
          (AppletApi.lastWakeError?.let { " ($it)" } ?: "") +
          ". If the Applet app was just installed or updated, open it once so Android allows starting it."
    if (applets.isEmpty()) return "no applets installed; create one with install_applet"
    return applets.joinToString("\n") { applet ->
      val desc = if (applet.description.isNotBlank()) ": ${applet.description}" else ""
      val commands = applet.commands.joinToString(", ").ifEmpty { "(none)" }
      val caps = applet.capabilities.joinToString(", ")
      "- ${applet.name}$desc | commands: $commands" + (if (caps.isNotEmpty()) " | capabilities: $caps" else "")
    }
  }

  internal fun formatRunResult(name: String, command: String, result: AppletCallResult): String {
    val job = result.jobId?.let { " [job ${it.take(8)}]" } ?: ""
    val head =
      if (result.ok) "succeeded: applet '$name' command '$command' ran headlessly$job"
      else "failed: ${result.error ?: "applet command failed"}$job"
    val output = capOutput(result.lines)
    return if (output.isEmpty()) head else "$head\noutput:\n$output"
  }

  internal fun formatInstallResult(result: AppletCallResult): String {
    val job = result.jobId?.let { " [job ${it.take(8)}]" } ?: ""
    val head = if (result.ok) "succeeded$job" else "failed: ${result.error ?: "install failed"}$job"
    val output = capOutput(result.lines)
    return if (output.isEmpty()) head else "$head\n$output"
  }

  private fun capOutput(lines: List<String>): String =
    lines.joinToString("\n").let { if (it.length <= MAX_OUTPUT_CHARS) it else it.take(MAX_OUTPUT_CHARS) + "…" }

  /** Schedules a notification at now + delay_minutes whose tap opens and auto-runs the applet. */
  suspend fun scheduleApplet(context: Context, parameters: String): String {
    val params =
      parse(ScheduleAppletParams::class.java, parameters)
        ?: return "failed: invalid schedule_applet parameters"
    if (params.name.isBlank() || params.command.isBlank()) {
      return "failed: name and command are required"
    }
    if (params.delay_minutes < 0) {
      return "failed: delay_minutes must not be negative"
    }
    if (params.delay_minutes > MAX_DELAY_MINUTES) {
      return "failed: delay_minutes must not exceed $MAX_DELAY_MINUTES (30 days)"
    }
    val target = targetTime(LocalDateTime.now(), params.delay_minutes)
    val triggerAt = target.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val headless =
      AppletApi.schedule(
        context,
        params.name.trim(),
        params.command.trim(),
        triggerAt,
        params.title,
        params.message,
      )
    if (headless != null) {
      return if (headless.ok) {
        "succeeded: applet '${params.name}' command '${params.command}' scheduled headlessly at $target" +
          (headless.scheduleId?.let { " [schedule ${it.take(8)}]" } ?: "")
      } else {
        "failed: ${headless.error ?: "could not schedule applet"}"
      }
    }
    // Fallback for runtimes without the headless schedule API: notification whose tap runs the UI.
    val notification =
      ScheduleNotificationParams(
        title = params.title,
        message = params.message,
        hour = target.hour,
        minute = target.minute,
        deeplink = appletRunUri(params.name, params.command),
        year = target.year,
        month = target.monthValue,
        day = target.dayOfMonth,
      )
    val json = moshi.adapter(ScheduleNotificationParams::class.java).toJson(notification)
    val result = IntentHandler.scheduleNotification(context, json)
    return if (result == "succeeded") {
      "succeeded: applet '${params.name}' command '${params.command}' scheduled at $target"
    } else {
      "failed: could not schedule notification"
    }
  }

  private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

  private fun <T> parse(type: Class<T>, json: String): T? =
    try {
      moshi.adapter(type).fromJson(json)
    } catch (e: Exception) {
      Log.e(TAG, "failed to parse parameters: $json", e)
      null
    }
}
