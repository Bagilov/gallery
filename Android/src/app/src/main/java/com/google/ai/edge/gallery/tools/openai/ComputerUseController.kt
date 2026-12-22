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

import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.util.Log
import com.google.ai.edge.gallery.accessibility.DeviceControlService
import com.google.ai.edge.gallery.data.DataStoreRepository
import com.google.ai.edge.gallery.intents.AccessSettings
import com.google.ai.edge.gallery.intents.FileSystemHandler
import com.google.ai.edge.gallery.tools.AskDeviceControlPermissionAction
import com.google.ai.edge.gallery.tools.PermissionResult
import com.google.ai.edge.gallery.tools.ToolAction
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

private const val TAG = "AGComputerUseController"
private const val ALWAYS_ALLOW_KEY = "tool___computer_use_always_allow"
private const val ACTION_TIMEOUT_MS = 15_000L

/**
 * Executes `computer_use` actions through [DeviceControlService]. Every session asks the user for
 * permission before the first device action (with an "always allow" option persisted in the data
 * store), mirroring the MCP permission flow.
 */
class ComputerUseController(
  private val context: Context,
  private val dataStoreRepository: DataStoreRepository,
) {
  /** Runs one action described by [actionJson]; returns a structured tool result. */
  suspend fun execute(
    actionJson: String,
    actionChannel: SendChannel<ToolAction>?,
  ): Map<String, String> =
    withContext(Dispatchers.Main) {
      try {
        val action = JSONObject(actionJson.ifEmpty { "{}" })
        val name = action.optString("action", "").lowercase()
        if (name == "status") return@withContext status()
        if (name == "enable") return@withContext openAccessibilitySettings()
        if (name == "app_info") return@withContext openAppInfo()
        if (!DeviceControlService.isRunning()) {
          return@withContext mapOf(
            "status" to "failed",
            "error" to
              "Device control is not enabled. Ask the user to enable \"Edge Gallery agent " +
                "control\" in Settings > Accessibility, or call computer_use with " +
                "{\"action\":\"enable\"} to open that settings page." +
                AccessSettings.restrictedSettingsHint(context),
          )
        }
        val permitted = askPermissionIfNeeded(name, action, actionChannel)
        if (!permitted) {
          return@withContext mapOf("status" to "failed", "error" to "Permission denied by user")
        }
        runAction(name, action)
      } catch (e: Exception) {
        Log.e(TAG, "computer_use failed", e)
        mapOf("status" to "failed", "error" to (e.message ?: "computer_use failed"))
      }
    }

  private fun status(): Map<String, String> =
    mapOf(
      "status" to "succeeded",
      "result" to
        if (DeviceControlService.isRunning()) "device control is enabled"
        else "device control is not enabled",
    )

  private fun openAccessibilitySettings(): Map<String, String> {
    context.startActivity(AccessSettings.accessibilitySettingsIntent())
    return mapOf(
      "status" to "succeeded",
      "result" to
        "Opened accessibility settings. Ask the user to enable \"Edge Gallery agent control\", " +
          "then retry." + AccessSettings.restrictedSettingsHint(context),
    )
  }

  private fun openAppInfo(): Map<String, String> {
    context.startActivity(AccessSettings.appDetailsIntent(context))
    return mapOf(
      "status" to "succeeded",
      "result" to
        "Opened the app info page. Ask the user to tap the top-right menu and enable 'Allow " +
          "restricted settings' (required for sideloaded installs), then call computer_use with " +
          "{\"action\":\"enable\"} to open Accessibility and turn on the service.",
    )
  }

  private suspend fun askPermissionIfNeeded(
    name: String,
    action: JSONObject,
    actionChannel: SendChannel<ToolAction>?,
  ): Boolean {
    if (dataStoreRepository.readSecret(ALWAYS_ALLOW_KEY) == "1") return true
    if (actionChannel == null) return false
    val permissionAction =
      AskDeviceControlPermissionAction(actionDescription = "$name ${action.toString().take(200)}")
    actionChannel.send(permissionAction)
    return when (permissionAction.result.await()) {
      PermissionResult.DENY -> false
      PermissionResult.ALLOW_ONCE -> true
      PermissionResult.ALWAYS_ALLOW -> {
        dataStoreRepository.saveSecret(ALWAYS_ALLOW_KEY, "1")
        true
      }
    }
  }

  private suspend fun runAction(name: String, action: JSONObject): Map<String, String> {
    val service =
      DeviceControlService.instance
        ?: return mapOf("status" to "failed", "error" to "Device control service disconnected")
    return when (name) {
      "screenshot" -> {
        val bitmap =
          withTimeoutOrNull(ACTION_TIMEOUT_MS) { service.screenshot() }
            ?: return mapOf("status" to "failed", "error" to "screenshot timed out or failed")
        val dir = File(FileSystemHandler.rootDir(context), "screenshots").apply { mkdirs() }
        val file = File(dir, "screen_${System.currentTimeMillis()}.png")
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val relative = file.relativeTo(FileSystemHandler.rootDir(context).canonicalFile).path
        mapOf(
          "status" to "succeeded",
          "result" to
            "Saved screenshot to $relative (${bitmap.width}x${bitmap.height}). " +
            "Use read_file/export_file on it or inspect the UI with ui_tree.",
        )
      }
      "ui_tree" -> mapOf("status" to "succeeded", "result" to service.uiTree())
      "tap", "swipe" -> {
        val path = Path()
        if (name == "tap") {
          path.moveTo(action.getDouble("x").toFloat(), action.getDouble("y").toFloat())
        } else {
          path.moveTo(action.getDouble("x1").toFloat(), action.getDouble("y1").toFloat())
          path.lineTo(action.getDouble("x2").toFloat(), action.getDouble("y2").toFloat())
        }
        val duration = action.optLong("duration_ms", if (name == "tap") 50L else 300L)
        val ok = withTimeoutOrNull(ACTION_TIMEOUT_MS) { service.gesture(path, duration) } ?: false
        if (ok) mapOf("status" to "succeeded", "result" to "$name completed")
        else mapOf("status" to "failed", "error" to "$name gesture was cancelled")
      }
      "type" -> {
        val ok = service.typeText(action.optString("text", ""))
        if (ok) mapOf("status" to "succeeded", "result" to "text entered")
        else mapOf("status" to "failed", "error" to "no focused editable field; tap a field first")
      }
      "key" -> {
        val globalAction =
          when (action.optString("key", "").lowercase()) {
            "back" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" ->
              android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            else ->
              return mapOf("status" to "failed", "error" to "unsupported key; use back/home/recents/notifications")
          }
        val ok = service.performGlobalAction(globalAction)
        if (ok) mapOf("status" to "succeeded", "result" to "key pressed")
        else mapOf("status" to "failed", "error" to "global action failed")
      }
      "open_app" -> {
        val packageName = action.optString("package", "")
        val launchIntent =
          context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return mapOf("status" to "failed", "error" to "app not found: $packageName")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        mapOf("status" to "succeeded", "result" to "launched $packageName")
      }
      else ->
        mapOf(
          "status" to "failed",
          "error" to
            "unknown action '$name'. Supported: status, enable, screenshot, ui_tree, tap, " +
            "swipe, type, key, open_app",
        )
    }
  }
}