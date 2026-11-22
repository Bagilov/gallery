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

package com.google.ai.edge.gallery.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject

/**
 * Accessibility service that lets the agent observe and control the device UI (the on-device
 * equivalent of OpenAI `computer_use`): screenshots, taps, swipes, text input and UI tree reads.
 *
 * The user must explicitly enable the service in system accessibility settings; until then
 * [instance] stays null and the agent receives a structured "not enabled" status.
 */
class DeviceControlService : AccessibilityService() {
  companion object {
    @Volatile var instance: DeviceControlService? = null
      private set

    fun isRunning(): Boolean = instance != null
  }

  override fun onServiceConnected() {
    super.onServiceConnected()
    instance = this
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

  override fun onInterrupt() {}

  override fun onDestroy() {
    instance = null
    super.onDestroy()
  }

  /** Captures the default display; returns null on failure. */
  suspend fun screenshot(): Bitmap? =
    suspendCancellableCoroutine { continuation ->
      takeScreenshot(
        Display.DEFAULT_DISPLAY,
        mainExecutor,
        object : TakeScreenshotCallback {
          override fun onSuccess(result: ScreenshotResult) {
            val bitmap =
              Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                ?.copy(Bitmap.Config.ARGB_8888, false)
            result.hardwareBuffer.close()
            continuation.resume(bitmap)
          }

          override fun onFailure(errorCode: Int) {
            continuation.resume(null)
          }
        },
      )
    }

  /** Dispatches a stroke gesture; returns whether it completed successfully. */
  suspend fun gesture(path: Path, durationMs: Long): Boolean =
    suspendCancellableCoroutine { continuation ->
      val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(1, 5000))
      val gesture = GestureDescription.Builder().addStroke(stroke).build()
      dispatchGesture(
        gesture,
        object : GestureResultCallback() {
          override fun onCompleted(gestureDescription: GestureDescription?) {
            continuation.resume(true)
          }

          override fun onCancelled(gestureDescription: GestureDescription?) {
            continuation.resume(false)
          }
        },
        null,
      )
    }

  /** Types text into the currently focused editable field. */
  fun typeText(text: String): Boolean {
    val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
    val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
    val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    node.recycle()
    return ok
  }

  /** Returns a compact JSON description of the active window's interactive elements. */
  fun uiTree(): String {
    val root = rootInActiveWindow ?: return "{\"error\":\"no active window\"}"
    val nodes = JSONArray()
    collectNodes(root, nodes, depth = 0)
    root.recycle()
    return JSONObject().put("nodes", nodes).toString()
  }

  private fun collectNodes(node: AccessibilityNodeInfo, out: JSONArray, depth: Int) {
    if (depth > MAX_DEPTH || out.length() >= MAX_NODES) return
    val bounds = Rect().also { node.getBoundsInScreen(it) }
    val text = node.text?.toString().orEmpty()
    val description = node.contentDescription?.toString().orEmpty()
    val hasContent = text.isNotEmpty() || description.isNotEmpty()
    if (hasContent || node.isClickable || node.isEditable) {
      val entry =
        JSONObject().apply {
          put("class", node.className?.toString()?.substringAfterLast('.') ?: "")
          if (text.isNotEmpty()) put("text", text.take(200))
          if (description.isNotEmpty()) put("desc", description.take(200))
          put("bounds", JSONArray().put(bounds.left).put(bounds.top).put(bounds.right).put(bounds.bottom))
          if (node.isClickable) put("clickable", true)
          if (node.isEditable) put("editable", true)
          node.viewIdResourceName?.let { put("id", it.substringAfterLast('/')) }
        }
      out.put(entry)
    }
    for (i in 0 until node.childCount) {
      val child = node.getChild(i) ?: continue
      collectNodes(child, out, depth + 1)
      child.recycle()
    }
  }
}

private const val MAX_DEPTH = 25
private const val MAX_NODES = 400