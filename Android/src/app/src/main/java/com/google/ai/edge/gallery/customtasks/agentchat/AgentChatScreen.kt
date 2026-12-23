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

// Size exception (>300 lines): legacy monolithic chat screen hosting the tool-action loop and
// WebView runtimes; extracted sheets/dialogs live in sibling files.
package com.google.ai.edge.gallery.customtasks.agentchat

import android.content.Context
import android.os.Bundle
import android.util.Log
import android.graphics.Bitmap
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.google.ai.edge.gallery.GalleryEvent
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.agent.PromptExpander
import com.google.ai.edge.gallery.common.LOCAL_URL_BASE
import com.google.ai.edge.gallery.data.AgentSkillsURLs
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.Task
import com.google.ai.edge.gallery.firebaseAnalytics
import com.google.ai.edge.gallery.skills.formatSelectedSkills
import com.google.ai.edge.gallery.tools.AskInfoToolAction
import com.google.ai.edge.gallery.tools.AskDeviceControlPermissionAction
import com.google.ai.edge.gallery.tools.AskMcpToolCallPermissionAction
import com.google.ai.edge.gallery.tools.CallJsToolAction
import com.google.ai.edge.gallery.tools.ChooseSaveDirectoryToolAction
import com.google.ai.edge.gallery.tools.OpenAllFilesAccessToolAction
import com.google.ai.edge.gallery.tools.PermissionResult
import com.google.ai.edge.gallery.tools.PickFilesToolAction
import com.google.ai.edge.gallery.tools.RequestPermissionToolAction
import com.google.ai.edge.gallery.tools.SandboxJsToolAction
import com.google.ai.edge.gallery.tools.SandboxPythonToolAction
import com.google.ai.edge.gallery.tools.SkillProgressToolAction
import com.google.ai.edge.gallery.intents.AccessSettings
import com.google.ai.edge.gallery.intents.SafFileOperations
import com.google.ai.edge.gallery.tools.openai.JavaScriptSandbox
import com.google.ai.edge.gallery.tools.openai.PythonSandbox
import com.google.ai.edge.gallery.ui.common.BaseGalleryWebViewClient
import com.google.ai.edge.gallery.ui.common.GalleryWebView
import com.google.ai.edge.gallery.ui.common.chat.ChatMessage
import com.google.ai.edge.gallery.ui.common.chat.ChatMessageCollapsableProgressPanel
import com.google.ai.edge.gallery.ui.common.chat.ChatMessageImage
import com.google.ai.edge.gallery.ui.common.chat.ChatMessageText
import com.google.ai.edge.gallery.ui.common.chat.ChatMessageType
import com.google.ai.edge.gallery.ui.common.chat.ChatMessageWebView
import com.google.ai.edge.gallery.ui.common.chat.ChatSide
import com.google.ai.edge.gallery.ui.common.chat.LogMessage
import com.google.ai.edge.gallery.ui.common.chat.LogMessageLevel
import com.google.ai.edge.gallery.ui.common.chat.SendMessageTrigger
import com.google.ai.edge.gallery.ui.common.chat.convertToLitertMessage
import com.google.ai.edge.gallery.ui.llmchat.LlmChatScreen
import com.google.ai.edge.gallery.ui.llmchat.LlmChatViewModel
import com.google.ai.edge.gallery.ui.modelmanager.ModelManagerViewModel
import java.lang.Exception
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import android.os.SystemClock
import org.json.JSONTokener
import com.google.ai.edge.gallery.tools.PyodideToolAction
import com.google.ai.edge.gallery.tools.openai.PyodideRuntime
import com.google.ai.edge.gallery.services.AgentBackground

private const val TAG = "AGAgentChatScreen"
private val chatViewJavascriptInterface = ChatWebViewJavascriptInterface()

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentChatScreen(
  task: Task,
  modelManagerViewModel: ModelManagerViewModel,
  navigateUp: () -> Unit,
  agentTools: AgentTools,
  viewModel: AgentChatViewModel = hiltViewModel(),
  skillManagerViewModel: SkillManagerViewModel = hiltViewModel(),
  mcpManagerViewModel: McpManagerViewModel = hiltViewModel(),
  initialQuery: String? = null,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  agentTools.context = context
  agentTools.skillsProvider = skillManagerViewModel.skillManager
  agentTools.dataStoreRepository = skillManagerViewModel.skillManager.dataStoreRepository
  agentTools.mcpManagerViewModel = mcpManagerViewModel
  agentTools.taskId = task.id
  val density = LocalDensity.current
  val windowInfo = LocalWindowInfo.current
  val screenWidthDp = remember { with(density) { windowInfo.containerSize.width.toDp() } }
  var showSkillManagerBottomSheet by remember { mutableStateOf(false) }
  var showMcpManagerBottomSheet by remember { mutableStateOf(false) }
  var showAskInfoDialog by remember { mutableStateOf(false) }
  var currentAskInfoAction by remember { mutableStateOf<AskInfoToolAction?>(null) }
  var currentMcpPermissionAction by remember {
    mutableStateOf<AskMcpToolCallPermissionAction?>(null)
  }
  var askInfoInputValue by remember { mutableStateOf("") }
  var webViewRef: WebView? by remember { mutableStateOf(null) }
  val chatWebViewClient = remember { ChatWebViewClient(context = context) }
  var curSystemPrompt by remember { mutableStateOf(task.defaultSystemPrompt) }
  val systemPromptUpdatedMessage = stringResource(R.string.system_prompt_updated)
  var sendMessageTrigger by remember { mutableStateOf<SendMessageTrigger?>(null) }
  var showAlertForDisabledSkill by remember { mutableStateOf(false) }
  var disabledSkillName by remember { mutableStateOf("") }
  var showFileManagerBottomSheet by remember { mutableStateOf(false) }
  var showApiModelsBottomSheet by remember { mutableStateOf(false) }
  var currentDeviceControlAction by remember {
    mutableStateOf<AskDeviceControlPermissionAction?>(null)
  }
  var pendingPickFilesAction by remember { mutableStateOf<PickFilesToolAction?>(null) }
  var pendingChooseDirAction by remember { mutableStateOf<ChooseSaveDirectoryToolAction?>(null) }
  var sandboxWebViewRef: WebView? by remember { mutableStateOf(null) }
  var sandboxGeneration by remember { mutableStateOf(0) }
  val sandboxWebViewClient = remember { SandboxWebViewClient() }
  var pythonWebViewRef: WebView? by remember { mutableStateOf(null) }
  val pythonWebViewClient = remember { SandboxWebViewClient() }
  var pyodideWebViewRef: WebView? by remember { mutableStateOf(null) }
  val pyodideWebViewClient = remember { SandboxWebViewClient() }

  var currentPermissionAction by remember { mutableStateOf<RequestPermissionToolAction?>(null) }
  val permissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
      permissionGranted ->
      currentPermissionAction?.result?.complete(permissionGranted)
      currentPermissionAction = null
    }

  // Tool-driven file pick: imports the picked documents into the sandbox, then resumes the tool.
  val pickFilesLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
      val action = pendingPickFilesAction
      pendingPickFilesAction = null
      if (action != null) {
        scope.launch {
          val paths =
            withContext(Dispatchers.IO) {
              uris.mapNotNull { uri ->
                runCatching { SafFileOperations.importDocument(context, uri) }.getOrNull()
              }
            }
          action.result.complete(paths)
        }
      }
    }

  // Tool-driven save-directory grant: persists the tree permission, then resumes the tool.
  val saveDirLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
      val action = pendingChooseDirAction
      pendingChooseDirAction = null
      if (action != null) {
        if (uri == null) {
          action.result.complete("")
        } else {
          scope.launch {
            val name =
              withContext(Dispatchers.IO) {
                runCatching {
                    SafFileOperations.persistTree(context, agentTools.dataStoreRepository, uri)
                  }
                  .getOrDefault("")
              }
            action.result.complete(name)
          }
        }
      }
    }

  // Tool-driven "All files access" grant: opens the system settings page for this app. The agent
  // does not await a result because Android restarts the app when the grant changes.
  val allFilesAccessLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}

  LaunchedEffect(task) { viewModel.loadSystemPrompt(task) }
  val uiSystemPrompt by viewModel.uiSystemPrompt.collectAsState()

  // Collect UI states from view models. Ensure launched effect is triggered when the UI state is
  // updated.
  val llmChatUiState by viewModel.uiState.collectAsState()

  // Keep the process alive in the foreground while the agent is generating (long local-model
  // turns would otherwise be killed when the app goes to the background, especially on ColorOS).
  val backgroundContext = LocalContext.current
  LaunchedEffect(llmChatUiState.inProgress) {
    if (llmChatUiState.inProgress) {
      AgentBackground.start(backgroundContext, "agent-turn", "Агент думает…")
    } else {
      AgentBackground.stop(backgroundContext, "agent-turn")
    }
  }

  val modelManagerUiState by modelManagerViewModel.uiState.collectAsState()
  val skillUiState by skillManagerViewModel.uiState.collectAsState()
  val mcpUiState by mcpManagerViewModel.uiState.collectAsState()

  val skillCount = skillUiState.skills.count { it.skill.selected }
  val mcpCount = mcpUiState.mcpServers.count { it.mcpServer.enabled }
  val mcpToolsCount =
    mcpUiState.mcpServers
      .filter { it.mcpServer.enabled }
      .sumOf { it.mcpServer.toolsList.count { tool -> tool.enabled } }

  LaunchedEffect(uiSystemPrompt, mcpToolsCount) {
    curSystemPrompt = getEffectiveBaseSystemPrompt(uiSystemPrompt, mcpToolsCount > 0)
  }

  val selectedModel = modelManagerUiState.selectedModel
  val modelInitStatus by selectedModel.initStatusFlow.collectAsState()

  DisposableEffect(selectedModel.name, task.id) {
    if (selectedModel.setupAgentSkillTopK()) {
      modelManagerViewModel.updateConfigValuesUpdateTrigger()
    }

    onDispose {
      if (selectedModel.cleanupAgentSkillTopK()) {
        modelManagerViewModel.updateConfigValuesUpdateTrigger()
      }
    }
  }

  // The prompt supplied through a deep link (e.g. `...://llm_agent_chat/?query=...`), if any.
  //
  // Deep links are an untrusted, externally controlled input: any app, web page, QR code or
  // notification can open one. Because the agent can invoke tools and Android intents on the user's
  // behalf, this prompt is NEVER sent automatically. It is held here until the user reviews it in
  // [ExternalPromptConfirmationDialog] and explicitly confirms. Dismissing the dialog discards the
  // prompt; it is re-armed only when a new `initialQuery` arrives.
  var pendingExternalPrompt by
    remember(initialQuery) { mutableStateOf(initialQuery?.takeIf { it.isNotEmpty() }) }

  // A prompt typed by the user on the home screen (trusted, in-process) is sent automatically
  // once the model is ready.
  var pendingTrustedPrompt by remember { mutableStateOf(AgentPromptHandoff.consume()) }
  var pendingSessionId by remember { mutableStateOf(AgentPromptHandoff.consumeSession()) }
  LaunchedEffect(modelInitStatus, llmChatUiState.isResettingSession, pendingTrustedPrompt) {
    val prompt = pendingTrustedPrompt
    if (
      prompt != null &&
        modelInitStatus is Model.InitializationStatus.Initialized &&
        !llmChatUiState.isResettingSession
    ) {
      pendingTrustedPrompt = null
      sendMessageTrigger =
        SendMessageTrigger(
          model = selectedModel,
          messages = listOf(ChatMessageText(content = prompt, side = ChatSide.USER)),
        )
    }
  }

  LlmChatScreen(
    modelManagerViewModel = modelManagerViewModel,
    taskId = BuiltInTaskId.LLM_AGENT_CHAT,
    navigateUp = navigateUp,
    viewModel = viewModel,
    skillCount = skillCount,
    mcpCount = mcpCount,
    mcpToolsCount = mcpToolsCount,
    onFirstToken = { model ->
      scope.launch(Dispatchers.Main) {
        updateProgressPanel(viewModel = viewModel, model = model, agentTools = agentTools)
      }
    },
    onGenerateResponseDone = { model ->
      scope.launch(Dispatchers.Main) {
        // Show any image produced by tools.
        agentTools.resultImageToShow?.let { resultImage ->
          resultImage.base64?.let { base64 ->
            decodeBase64ToBitmap(base64String = base64)?.let { bitmap ->
              viewModel.addMessage(
                model = model,
                message =
                  ChatMessageImage(
                    bitmaps = listOf(bitmap),
                    imageBitMaps = listOf(bitmap.asImageBitmap()),
                    side = ChatSide.AGENT,
                    maxSize = (screenWidthDp.value * 0.8).toInt(),
                    latencyMs = -1.0f,
                    hideSenderLabel = true,
                  ),
              )
            }
          }
          // Clean up.
          agentTools.resultImageToShow = null
        }

        // Show any webview produced by tools.
        agentTools.resultWebviewToShow?.let { webview ->
          val url = webview.url ?: ""
          val iframe = webview.iframe == true
          val aspectRatio = webview.aspectRatio ?: 1.333f
          viewModel.addMessage(
            model = model,
            message =
              ChatMessageWebView(
                url = url,
                iframe = iframe,
                aspectRatio = aspectRatio,
                hideSenderLabel = true,
              ),
          )
          // Clean up.
          agentTools.resultWebviewToShow = null
        }
        updateProgressPanel(viewModel = viewModel, model = model, agentTools = agentTools)
      }
    },
    onResetSessionClickedOverride = { task, _, initialMessages, clearHistory ->
      resetSessionWithCurrentSkillsAndMcps(
        viewModel,
        modelManagerViewModel,
        skillManagerViewModel,
        task,
        curSystemPrompt,
        agentTools,
        initialMessages = initialMessages,
        clearHistory = clearHistory,
      )
    },
    onSkillClicked = { showSkillManagerBottomSheet = true },
    onMcpClicked = { showMcpManagerBottomSheet = true },
    onFilesClicked = { showFileManagerBottomSheet = true },
    onApiClicked = { showApiModelsBottomSheet = true },
    initialSessionId = pendingSessionId,
    onInitialSessionConsumed = { pendingSessionId = null },
    showImagePicker = true,
    showAudioPicker = true,
    getActiveSkills = {
      skillManagerViewModel.getSelectedSkills().map { skill ->
        skillManagerViewModel.getSkillShortId(skill)
      }
    },
    composableBelowMessageList = { model ->
      val actionChannel = agentTools.receiveActionChannel
      val doneIcon = ImageVector.vectorResource(R.drawable.skill)
      // Use rememberUpdatedState to ensure that LaunchedEffect captures the
      // latest active model when the model is switched during an ongoing skill execution.
      val currentModel by androidx.compose.runtime.rememberUpdatedState(model)
      LaunchedEffect(actionChannel) {
        for (action in actionChannel) {
          Log.d(TAG, "Handling action: $action")
          when (action) {
            is SkillProgressToolAction -> {
              viewModel.updateCollapsableProgressPanelMessage(
                model = currentModel,
                title = action.label,
                inProgress = action.inProgress,
                doneIcon = doneIcon,
                addItemTitle = action.addItemTitle,
                addItemDescription = action.addItemDescription,
                customData = action.customData,
              )
            }
            is CallJsToolAction -> {
              val skillName =
                if (action.url.contains("/skills/")) {
                  action.url.substringAfter("/skills/").substringBefore("/")
                } else if (action.url.startsWith(LOCAL_URL_BASE + "/")) {
                  action.url.substringAfter(LOCAL_URL_BASE + "/").substringBefore("/")
                } else {
                  action.url
                }
              val skill = skillManagerViewModel.getSkill(name = skillName)
              val skillId = skill?.let { skillManagerViewModel.getSkillShortId(it) } ?: "xxxx"
              try {
                // Set up a safety net timeout so we NEVER hang the chat or tool execution
                launch {
                  delay(60000L) // 60 seconds max
                  if (!action.result.isCompleted) {
                    Log.e(TAG, "JS Execution timed out, completing with error.")
                    Log.d(
                      TAG,
                      "Analytics: skill_execution, capability_name=${task.id}, skill_name=$skillName, success=false, error_type=timeout",
                    )
                    firebaseAnalytics?.logEvent(
                      GalleryEvent.SKILL_EXECUTION.id,
                      Bundle().apply {
                        putString("capability_name", task.id)
                        putString("skill_name", skillName)
                        putString("skill_id", skillId)
                        putBoolean("success", false)
                        putString("error_type", "timeout")
                      },
                    )
                    action.result.complete(
                      "{\"error\": \"Skill execution timed out. Please check network connection.\"}"
                    )
                  }
                }

                // Load url.
                suspendCancellableCoroutine<Unit> { continuation ->
                  chatWebViewClient.setPageLoadListener {
                    chatWebViewClient.setPageLoadListener(null)
                    continuation.resume(Unit)
                  }
                  Log.d(TAG, "Loading url: ${action.url}")
                  webViewRef?.loadUrl(action.url)
                }

                // Execute JS.
                Log.d(TAG, "Start to run js")
                chatViewJavascriptInterface.onResultListener = { result ->
                  Log.d(TAG, "Got result:\n$result")
                  action.result.complete(result)
                  val isSuccess = !result.contains("\"error\":")
                  val errorType = if (isSuccess) "" else "js_error"
                  Log.d(
                    TAG,
                    "Analytics: skill_execution, capability_name=${task.id}, skill_name=$skillName, success=$isSuccess, error_type=$errorType",
                  )
                  firebaseAnalytics?.logEvent(
                    GalleryEvent.SKILL_EXECUTION.id,
                    Bundle().apply {
                      putString("capability_name", task.id)
                      putString("skill_name", skillName)
                      putString("skill_id", skillId)
                      putBoolean("success", isSuccess)
                      putString("error_type", errorType)
                    },
                  )
                }

                val safeData = JSONObject.quote(action.data)
                val safeSecret = JSONObject.quote(action.secret)
                val script =
                  """
                  (async function() {
                      var startTs = Date.now();
                      while(true) {
                        if (typeof ai_edge_gallery_get_result === 'function') {
                          break;
                        }
                        await new Promise(resolve=>{
                          setTimeout(resolve, 100)
                        });
                        if (Date.now() - startTs > 10000) {
                          break;
                        }
                      }
                      var result = await ai_edge_gallery_get_result($safeData, $safeSecret);
                      AiEdgeGallery.onResultReady(result);
                  })()
                  """
                    .trimIndent()
                webViewRef?.evaluateJavascript(script, null)
              } catch (e: Exception) {
                Log.d(
                  TAG,
                  "Analytics: skill_execution, capability_name=${task.id}, skill_name=$skillName, success=false, error_type=exception",
                )
                firebaseAnalytics?.logEvent(
                  GalleryEvent.SKILL_EXECUTION.id,
                  Bundle().apply {
                    putString("capability_name", task.id)
                    putString("skill_name", skillName)
                    putString("skill_id", skillId)
                    putBoolean("success", false)
                    putString("error_type", "exception")
                  },
                )
                action.result.completeExceptionally(e)
              }
            }
            is AskInfoToolAction -> {
              currentAskInfoAction = action
              askInfoInputValue = "" // Reset input
              showAskInfoDialog = true
            }
            is RequestPermissionToolAction -> {
              currentPermissionAction = action
              permissionLauncher.launch(action.permission)
            }
            is AskMcpToolCallPermissionAction -> {
              currentMcpPermissionAction = action
            }
            is AskDeviceControlPermissionAction -> {
              currentDeviceControlAction = action
            }
            is PickFilesToolAction -> {
              pendingPickFilesAction = action
              val mimeTypes = action.mimeTypes.toTypedArray().ifEmpty { arrayOf("*/*") }
              pickFilesLauncher.launch(mimeTypes)
            }
            is ChooseSaveDirectoryToolAction -> {
              pendingChooseDirAction = action
              saveDirLauncher.launch(null)
            }
            is OpenAllFilesAccessToolAction -> {
              allFilesAccessLauncher.launch(AccessSettings.allFilesAccessIntent(context))
            }
            is SandboxJsToolAction -> {
              launch {
                try {
                  if (!sandboxWebViewClient.isLoaded) {
                    withTimeoutOrNull(10_000L) {
                      suspendCancellableCoroutine<Unit> { continuation ->
                        sandboxWebViewClient.setPageLoadListener {
                          sandboxWebViewClient.setPageLoadListener(null)
                          continuation.resume(Unit)
                        }
                      }
                    }
                  }
                  val webView = sandboxWebViewRef
                  if (webView == null || !sandboxWebViewClient.isLoaded) {
                    action.result.complete("{\"error\":\"sandbox runtime is not ready\"}")
                    return@launch
                  }
                  val script = "window.__runSandbox(${JSONObject.quote(action.code)})"
                  // A synchronous JS loop cannot be interrupted inside the renderer: when the
                  // callback does not arrive in time, answer with a timeout and recreate the
                  // sandbox WebView so the next call starts from a clean page.
                  val watchdog =
                    launch {
                      delay(58_000L)
                      if (!action.result.isCompleted) {
                        sandboxGeneration += 1
                        sandboxWebViewRef = null
                        action.result.complete(
                          "{\"error\":\"code execution timed out after 58s\"}"
                        )
                      }
                    }
                  webView.evaluateJavascript(script) { raw ->
                    watchdog.cancel()
                    if (raw == null || raw == "null") {
                      action.result.complete("{\"error\":\"sandbox function is not available\"}")
                    } else {
                      action.result.complete(raw)
                    }
                  }
                } catch (e: CancellationException) {
                  throw e
                } catch (e: Exception) {
                  action.result.completeExceptionally(e)
                }
              }
            }
            is SandboxPythonToolAction -> {
              launch {
                try {
                  if (!pythonWebViewClient.isLoaded) {
                    withTimeoutOrNull(10_000L) {
                      suspendCancellableCoroutine<Unit> { continuation ->
                        pythonWebViewClient.setPageLoadListener {
                          pythonWebViewClient.setPageLoadListener(null)
                          continuation.resume(Unit)
                        }
                      }
                    }
                  }
                  val webView = pythonWebViewRef
                  if (webView == null || !pythonWebViewClient.isLoaded) {
                    action.result.complete("{\"error\":\"python runtime is not ready\"}")
                    return@launch
                  }
                  val script = "window.__runPython(${JSONObject.quote(action.code)})"
                  webView.evaluateJavascript(script) { raw ->
                    if (raw == null || raw == "null") {
                      action.result.complete("{\"error\":\"python function is not available\"}")
                    } else {
                      action.result.complete(raw)
                    }
                  }
                } catch (e: CancellationException) {
                  throw e
                } catch (e: Exception) {
                  action.result.completeExceptionally(e)
                }
              }
            }
            is PyodideToolAction -> {
              launch {
                val webView = pyodideWebViewRef
                if (webView == null) {
                  action.result.complete("{\"error\":\"python runtime is not ready\"}")
                  return@launch
                }
                try {
                  var ready = false
                  val readyDeadline = SystemClock.elapsedRealtime() + 20_000
                  while (SystemClock.elapsedRealtime() < readyDeadline) {
                    val t = evalJs(webView, "typeof window.__pyCall")
                    if (t == "\"function\"") {
                      ready = true
                      break
                    }
                    delay(250)
                  }
                  if (!ready) {
                    action.result.complete(
                      "{\"error\":\"python runtime failed to load (Pyodide CDN unreachable or blocked)\"}"
                    )
                    return@launch
                  }
                  val op = JSONObject.quote(action.operation)
                  val payload = JSONObject.quote(action.payload)
                  webView.evaluateJavascript("window.__pyCall($op, $payload)", null)
                  val deadline = SystemClock.elapsedRealtime() + 240_000
                  while (SystemClock.elapsedRealtime() < deadline) {
                    delay(250)
                    val raw = evalJs(webView, "window.__pyResult")
                    if (raw != null && raw != "null" && raw != "\"null\"") {
                      val inner =
                        runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull() ?: raw
                      action.result.complete(inner)
                      return@launch
                    }
                  }
                  action.result.complete("{\"error\":\"python operation timed out\"}")
                } catch (e: CancellationException) {
                  throw e
                } catch (e: Exception) {
                  action.result.complete("{\"error\":\"python operation failed\"}")
                }
              }
            }
          }
        }
      }

      GalleryWebView(
        modifier = Modifier.size(300.dp),
        onWebViewCreated = { webView ->
          webViewRef = webView
          webView.addJavascriptInterface(chatViewJavascriptInterface, "AiEdgeGallery")
        },
        customWebViewClient = chatWebViewClient,
        onConsoleMessage = { consoleMessage ->
          consoleMessage?.let { curConsoleMessage ->
            // Create a LogMessage from the ConsoleMessage and add it to the progress panel.
            val logMessage =
              LogMessage(
                level =
                  when (curConsoleMessage.messageLevel()) {
                    ConsoleMessage.MessageLevel.LOG -> LogMessageLevel.Info
                    ConsoleMessage.MessageLevel.ERROR -> LogMessageLevel.Error
                    ConsoleMessage.MessageLevel.WARNING -> LogMessageLevel.Warning
                    else -> LogMessageLevel.Info
                  },
                source = curConsoleMessage.sourceId(),
                lineNumber = curConsoleMessage.lineNumber(),
                message = curConsoleMessage.message(),
              )
            viewModel.addLogMessageToLastCollapsableProgressPanel(
              model = model,
              logMessage = logMessage,
            )
            Log.d(
              TAG,
              "${curConsoleMessage.message()} " +
                "-- From line ${curConsoleMessage.lineNumber()} of ${curConsoleMessage.sourceId()}",
            )
          }
        },
      )

      // Isolated code-interpreter runtime: no JavaScript bridge, no file access, separate from
      // the skill WebView above. Results are read via evaluateJavascript's value callback.
      key(sandboxGeneration) {
        GalleryWebView(
          modifier = Modifier.size(1.dp),
          initialUrl = JavaScriptSandbox.DATA_URL,
          allowFileAccess = false,
          customWebViewClient = sandboxWebViewClient,
          onWebViewCreated = { webView -> sandboxWebViewRef = webView },
        )
      }

      // Isolated built-in Python runtime (Skulpt). The page and its sibling Skulpt assets load
      // from file:///android_asset, which stays accessible regardless of allowFileAccess, so file
      // access is disabled. Skulpt exposes a `jseval` builtin to Python code; cross-origin
      // file/http access remains blocked by the default WebView settings.
      GalleryWebView(
        modifier = Modifier.size(1.dp),
        initialUrl = PythonSandbox.ASSET_URL,
        allowFileAccess = false,
        customWebViewClient = pythonWebViewClient,
        onWebViewCreated = { webView -> pythonWebViewRef = webView },
      )

      // Self-contained agent Python runtime: Pyodide (CPython -> WASM) in an isolated WebView,
      // loaded with the CDN base URL so pyodide.js/wasm/stdlib/micropip load same-origin.
      val pyodideContext = LocalContext.current
      val pyodideHtml =
        remember {
          pyodideContext.assets.open(PyodideRuntime.ASSET_NAME).bufferedReader().use { it.readText() }
        }
      GalleryWebView(
        modifier = Modifier.size(1.dp),
        initialUrl = "about:blank",
        allowFileAccess = false,
        customWebViewClient = pyodideWebViewClient,
        onWebViewCreated = { webView ->
          pyodideWebViewRef = webView
          webView.settings.domStorageEnabled = true
          webView.loadDataWithBaseURL(
            PyodideRuntime.BASE_URL,
            pyodideHtml,
            "text/html",
            "utf-8",
            null,
          )
        },
      )
    },
    allowEditingSystemPrompt = true,
    curSystemPrompt = curSystemPrompt,
    onSystemPromptChanged = { newPrompt ->
      curSystemPrompt = newPrompt
      viewModel.applySystemPromptChange(
        task = task,
        model = modelManagerViewModel.uiState.value.selectedModel,
        newPrompt = newPrompt,
        systemPromptUpdatedMessage = systemPromptUpdatedMessage,
      )
    },
    emptyStateComposable = { model ->
      val uiState by viewModel.uiState.collectAsState()
      val initStatus by model.initStatusFlow.collectAsState()
      Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
          !WindowInsets.isImeVisible,
          enter = fadeIn(animationSpec = tween(200)),
          exit = fadeOut(animationSpec = tween(200)),
        ) {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
              modifier =
                Modifier.align(Alignment.Center)
                  .padding(horizontal = 48.dp)
                  .padding(bottom = 48.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Text(
                stringResource(R.string.introducing),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
              )
              Text(
                stringResource(R.string.agent_skills),
                style =
                  MaterialTheme.typography.headlineLarge.copy(
                    fontWeight = FontWeight.Medium,
                    brush =
                      Brush.linearGradient(colors = listOf(Color(0xFF85B1F8), Color(0xFF3174F1))),
                  ),
                modifier = Modifier.padding(top = 12.dp, bottom = 16.dp),
                textAlign = TextAlign.Center,
              )
              Text(
                AnnotatedString.fromHtml(
                  stringResource(
                    R.string.agent_skills_intro,
                    AgentSkillsURLs.REPOSITORY,
                    AgentSkillsURLs.DISCUSSIONS,
                    stringResource(R.string.agent_skills),
                  )
                ),
                style =
                  MaterialTheme.typography.headlineSmall.copy(fontSize = 16.sp, lineHeight = 22.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
              )
            }
          }
        }

        Row(
          modifier =
            Modifier.align(Alignment.BottomCenter)
              .horizontalScroll(rememberScrollState())
              .padding(horizontal = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          for (promptChip in getTryOutChips(LocalContext.current)) {
            if (
              promptChip.skillName == "learn-something-new" &&
                selectedModel.name != "Gemma-4-E4B-it"
            ) {
              continue
            }
            FilledTonalButton(
              enabled =
                initStatus is Model.InitializationStatus.Initialized && !uiState.isResettingSession,
              onClick = {
                // Skill is selected, trigger sending the message.
                if (skillManagerViewModel.isSkillSelected(promptChip.skillName)) {
                  sendMessageTrigger =
                    SendMessageTrigger(
                      model = model,
                      messages =
                        listOf(ChatMessageText(content = promptChip.prompt, side = ChatSide.USER)),
                    )
                  firebaseAnalytics?.logEvent(
                    GalleryEvent.BUTTON_CLICKED.id,
                    Bundle().apply {
                      putString("event_type", "agent_skills_prompt_chip")
                      putString("button_id", promptChip.label)
                    },
                  )
                }
                // Skill is not selected, show alert dialog.
                else {
                  disabledSkillName = promptChip.skillName
                  showAlertForDisabledSkill = true
                }
              },
              contentPadding = PaddingValues(horizontal = 12.dp),
            ) {
              Icon(promptChip.icon, contentDescription = null, modifier = Modifier.size(20.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text(promptChip.label)
            }
          }
        }
      }
    },
    sendMessageTrigger = sendMessageTrigger,
  )

  if (showAskInfoDialog && currentAskInfoAction != null) {
    val action = currentAskInfoAction!!
    SecretEditorDialog(
      title = action.dialogTitle,
      fieldLabel = action.fieldLabel,
      value = askInfoInputValue,
      onValueChange = { askInfoInputValue = it },
      onDone = {
        action.result.complete(askInfoInputValue)
        showAskInfoDialog = false
        currentAskInfoAction = null
      },
      onDismiss = {
        action.result.complete("")
        showAskInfoDialog = false
        currentAskInfoAction = null
      },
    )
  }

  if (currentMcpPermissionAction != null) {
    val action = currentMcpPermissionAction!!
    McpToolCallPermissionDialog(
      toolName = action.toolName,
      argument = action.argument,
      onResult = { result ->
        action.result.complete(result)
        if (result == PermissionResult.ALWAYS_ALLOW) {
          val serverState =
            mcpManagerViewModel.uiState.value.mcpServers.find { serverState ->
              serverState.mcpServer.toolsList.any { it.name == action.toolName }
            }
          serverState?.mcpServer?.url?.let { url ->
            mcpManagerViewModel.setMcpToolAlwaysAllow(
              url = url,
              toolName = action.toolName,
              alwaysAllow = true,
            )
          }
        }
        currentMcpPermissionAction = null
      },
    )
  }

  if (showSkillManagerBottomSheet) {
    SkillManagerBottomSheet(
      agentTools = agentTools,
      skillManagerViewModel = skillManagerViewModel,
      onDismiss = { selectedSkillsChanged ->
        // Hide sheet.
        showSkillManagerBottomSheet = false

        // Reset session when selected skills changed.
        if (selectedSkillsChanged) {
          Log.d(TAG, "Selected skill changed. Resetting conversation.")
          resetSessionWithCurrentSkillsAndMcps(
            viewModel,
            modelManagerViewModel,
            skillManagerViewModel,
            task,
            curSystemPrompt,
            agentTools,
          )
        }
      },
    )
  }

  if (showMcpManagerBottomSheet) {
    McpManagerBottomSheet(
      mcpManagerViewModel = mcpManagerViewModel,
      onDismiss = { selectMcpsAndToolsChanged ->
        showMcpManagerBottomSheet = false
        if (selectMcpsAndToolsChanged) {
          Log.d(TAG, "Selected MCPs or tools changed. Resetting conversation.")
          resetSessionWithCurrentSkillsAndMcps(
            viewModel,
            modelManagerViewModel,
            skillManagerViewModel,
            task,
            curSystemPrompt,
            agentTools,
          )
        }
      },
    )
  }

  if (showFileManagerBottomSheet) {
    FileManagerBottomSheet(
      dataStoreRepository = agentTools.dataStoreRepository,
      onDismiss = { showFileManagerBottomSheet = false },
    )
  }

  if (showApiModelsBottomSheet) {
    ApiModelsBottomSheet(
      onDismiss = { showApiModelsBottomSheet = false },
      onActivationChanged = { apiActiveNow ->
        scope.launch(Dispatchers.Default) {
          modelManagerViewModel.initializeModel(
            context = context,
            task = task,
            model = selectedModel,
            force = true,
            forApi = apiActiveNow,
          )
        }
      },
    )
  }

  currentDeviceControlAction?.let { action ->
    DeviceControlPermissionDialog(
      actionDescription = action.actionDescription,
      onResult = { result ->
        action.result.complete(result)
        currentDeviceControlAction = null
      },
    )
  }

  if (showAlertForDisabledSkill) {
    AlertDialog(
      onDismissRequest = { showAlertForDisabledSkill = false },
      title = { Text(stringResource(R.string.disabled_skill_dialog_title, disabledSkillName)) },
      text = { Text(stringResource(R.string.enable_skill_dialog_content)) },
      confirmButton = {
        Button(onClick = { showAlertForDisabledSkill = false }) {
          Text(stringResource(R.string.ok))
        }
      },
    )
  }

  pendingExternalPrompt?.let { prompt ->
    ExternalPromptConfirmationDialog(
      prompt = prompt,
      // Only allow sending once the model can actually accept a message.
      sendEnabled =
        modelInitStatus is Model.InitializationStatus.Initialized &&
          !llmChatUiState.isResettingSession,
      onConfirm = {
        pendingExternalPrompt = null
        sendMessageTrigger =
          SendMessageTrigger(
            model = selectedModel,
            messages = listOf(ChatMessageText(content = prompt, side = ChatSide.USER)),
          )
      },
      onDismiss = { pendingExternalPrompt = null },
    )
  }
}

private fun updateProgressPanel(viewModel: LlmChatViewModel, model: Model, agentTools: AgentTools) {
  // Update status.
  val lastProgressPanelMessage =
    viewModel.getLastMessageWithType(
      model = model,
      type = ChatMessageType.COLLAPSABLE_PROGRESS_PANEL,
    )
  if (
    lastProgressPanelMessage != null &&
      lastProgressPanelMessage is ChatMessageCollapsableProgressPanel
  ) {
    if (lastProgressPanelMessage.title.startsWith("Loading")) {
      agentTools.sendToolAction(
        SkillProgressToolAction(
          label = lastProgressPanelMessage.title.replace("Loading", "Loaded"),
          inProgress = false,
        )
      )
    } else if (lastProgressPanelMessage.title.startsWith("Calling")) {
      agentTools.sendToolAction(
        SkillProgressToolAction(
          label = lastProgressPanelMessage.title.replace("Calling", "Called"),
          inProgress = false,
        )
      )
    } else if (lastProgressPanelMessage.title.startsWith("Executing")) {
      agentTools.sendToolAction(
        SkillProgressToolAction(
          label = lastProgressPanelMessage.title.replace("Executing", "Executed"),
          inProgress = false,
        )
      )
    } else {
      agentTools.sendToolAction(
        SkillProgressToolAction(label = lastProgressPanelMessage.title, inProgress = false)
      )
    }
  }
}

private fun resetSessionWithCurrentSkillsAndMcps(
  viewModel: LlmChatViewModel,
  modelManagerViewModel: ModelManagerViewModel,
  skillManagerViewModel: SkillManagerViewModel,
  task: Task,
  curSystemPrompt: String,
  agentTools: AgentTools,
  onDone: (Model) -> Unit = {},
  initialMessages: List<ChatMessage> = listOf(),
  clearHistory: Boolean = true,
) {
  val model = modelManagerViewModel.uiState.value.selectedModel
  val litertMessages = initialMessages.mapNotNull { convertToLitertMessage(it) }
  val toolsPrompt = agentTools.mcpManagerViewModel.getToolsPrompt()
  val actualSystemPrompt = getEffectiveBaseSystemPrompt(curSystemPrompt, toolsPrompt.isNotEmpty())

  val selectedSkills =
    runBlocking(Dispatchers.Default) { skillManagerViewModel.skillManager.getAvailableSkills() }
  val finalSystemPrompt =
    PromptExpander()
      .formatSystemInstructions(
        template = actualSystemPrompt,
        substitutions =
          mapOf(
            "___SKILLS___" to formatSelectedSkills(selectedSkills),
            "___TOOLS___" to toolsPrompt,
          ),
      )

  viewModel.resetSession(
    task = task,
    model = model,
    systemInstruction = finalSystemPrompt,
    actionChannel = agentTools.sendActionChannel,
    supportImage = model.supportImage,
    supportAudio = model.supportAudio,
    onDone = { onDone(model) },
    enableConversationConstrainedDecoding = true,
    initialMessages = litertMessages,
    clearHistory = clearHistory,
  )
}

class ChatWebViewJavascriptInterface {
  var onResultListener: ((String) -> Unit)? = null

  @JavascriptInterface
  fun onResultReady(result: String) {
    onResultListener?.invoke(result)
  }
}

class ChatWebViewClient(val context: Context) : BaseGalleryWebViewClient(context = context) {
  private var onPageLoaded: (() -> Unit)? = null

  fun setPageLoadListener(listener: (() -> Unit)?) {
    onPageLoaded = listener
  }

  override fun onPageFinished(view: WebView?, url: String?) {
    super.onPageFinished(view, url)
    Log.d(TAG, "page loaded")
    onPageLoaded?.invoke()
  }
}

/** Page-load tracking for the isolated code-interpreter WebView. */
class SandboxWebViewClient : WebViewClient() {
  var isLoaded = false
    private set

  private var onPageLoaded: (() -> Unit)? = null

  fun setPageLoadListener(listener: (() -> Unit)?) {
    onPageLoaded = listener
  }

  override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
    super.onPageStarted(view, url, favicon)
    isLoaded = false
  }

  override fun onPageFinished(view: WebView?, url: String?) {
    super.onPageFinished(view, url)
    isLoaded = true
    onPageLoaded?.invoke()
  }

  override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
    isLoaded = false
    return true
  }
}

private suspend fun evalJs(webView: WebView, script: String): String? =
  suspendCancellableCoroutine { continuation ->
    webView.evaluateJavascript(script) { value -> continuation.resume(value) }
  }
