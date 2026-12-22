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
import android.util.Base64
import android.util.Log
import com.google.ai.edge.gallery.data.DataStoreRepository
import com.google.ai.edge.gallery.intents.FileSystemHandler
import com.google.ai.edge.gallery.mcp.McpServersProvider
import com.google.ai.edge.gallery.services.vectorsearch.SemanticSearchService
import com.google.ai.edge.gallery.tools.AskInfoToolAction
import com.google.ai.edge.gallery.tools.CallJsSkillResultImage
import com.google.ai.edge.gallery.tools.RunMcpTool
import com.google.ai.edge.gallery.tools.SandboxJsToolAction
import com.google.ai.edge.gallery.tools.SkillProgressToolAction
import com.google.ai.edge.gallery.tools.ToolDefinition
import com.google.ai.edge.gallery.tools.ToolExecutionContext
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

private const val TAG = "AGOpenAiAgentsTools"
private const val IMAGE_KEY_SECRET = "tool___image_generation_api_key"

/**
 * A [ToolDefinition] exposing the standard OpenAI Agents SDK hosted tool surface as Gallery tools,
 * implemented with on-device capabilities:
 *
 * - `web_search`: keyless DuckDuckGo + Wikipedia search.
 * - `file_search`: name/content search over the agent file sandbox.
 * - `semantic_search`: meaning-based search over the background-indexed device text files.
 * - `code_interpreter`: JavaScript in an isolated WebView (no Python runtime exists on-device).
 * - `image_generation`: OpenAI-compatible images API with a user-supplied key; result is saved to
 *   the sandbox and shown in chat.
 * - `computer_use`: device control through the accessibility service (user-enabled, per-session
 *   permission prompt).
 * - `local_shell`: a virtual shell over the file sandbox (Android apps cannot spawn an OS shell).
 * - `list_apps`: installed applications (name + package) via PackageManager.
 * - `hosted_mcp`: lists/calls connected MCP tools through the same permission gate as `run_mcp`.
 *
 * Method names are converted to snake_case by the LiteRT-LM tool runtime, so `webSearch` is
 * published to the model as `web_search`.
 */
class OpenAiAgentsToolSet(
  private val context: Context,
  private val mcpServersProvider: McpServersProvider,
  private val runMcpTool: RunMcpTool,
  private val dataStoreRepository: DataStoreRepository,
) : ToolDefinition {
  override val alwaysAllow: Boolean = true
  override var executionContext: ToolExecutionContext? = null

  /** Image produced by the last `image_generation` call, shown in chat after the turn. */
  var resultImageToShow: CallJsSkillResultImage? = null

  private val shell: SandboxShell by lazy { SandboxShell(FileSystemHandler.rootDir(context)) }
  private val computerUseController: ComputerUseController by lazy {
    ComputerUseController(context = context, dataStoreRepository = dataStoreRepository)
  }

  /** Searches the web and returns a short list of results. */
  @Tool(
    description =
      "Search the web for a query and return a short list of results with title, url and snippet."
  )
  fun webSearch(
    @ToolParam(description = "The search query.") query: String,
    @ToolParam(description = "Maximum number of results to return. Use 3 if not specified.")
    maxResults: Int,
  ): Map<String, String> {
    progress("Searching the web for \"$query\"")
    return try {
      val results =
        runBlocking(Dispatchers.IO) { WebSearchClient.search(query, maxResults.coerceIn(1, 5)) }
      if (results.isEmpty()) {
        mapOf("status" to "succeeded", "result" to "[]", "note" to "No results found.")
      } else {
        mapOf(
          "status" to "succeeded",
          "result" to WebSearchClient.capResultJson(WebSearchClient.toJson(results)),
        )
      }
    } catch (e: Exception) {
      Log.e(TAG, "web_search failed", e)
      mapOf("status" to "failed", "error" to (e.message ?: "web search failed"))
    }
  }

  /** Searches text files across the sandbox, granted save directories and device storage. */
  @Tool(
    description =
      "Search text files by name and content. Covers the agent sandbox, user-granted save folders (hits prefixed tree:<name>/) and, when all files access is granted, the whole device storage (hits prefixed device:). Returns matching paths with snippets."
  )
  fun fileSearch(
    @ToolParam(description = "The text to search for. Must not be empty.") query: String,
    @ToolParam(
      description = "Search scope: empty string = everywhere reachable; 'device' = device storage; a granted folder name = that folder; otherwise a sandbox subpath."
    )
    path: String,
    @ToolParam(description = "Maximum number of matches to return. Use 10 if not specified.")
    maxResults: Int,
  ): Map<String, String> {
    if (query.isBlank()) {
      return mapOf("status" to "failed", "error" to "query must not be empty")
    }
    progress("Searching files for \"$query\"")
    return try {
      val hits =
        runBlocking(Dispatchers.IO) {
          SandboxFileSearch.searchDevice(context, dataStoreRepository, query, path, maxResults)
        }
      mapOf("status" to "succeeded", "result" to SandboxFileSearch.toJson(hits))
    } catch (e: Exception) {
      Log.e(TAG, "file_search failed", e)
      mapOf("status" to "failed", "error" to (e.message ?: "file search failed"))
    }
  }

  /** Semantically searches the background-indexed device text files by meaning. */
  @Tool(
    description =
      "Semantic search over indexed device text files by meaning, not exact keywords. Returns the most relevant file chunks with path, similarity and text. Use for conceptual queries like 'notes about the trip budget'. If empty, files may still be indexing in the background."
  )
  fun semanticSearch(
    @ToolParam(description = "The natural-language query describing what to find.") query: String,
    @ToolParam(description = "Maximum number of chunks to return. Use 8 if not specified.")
    maxResults: Int,
  ): Map<String, String> {
    if (query.isBlank()) {
      return mapOf("status" to "failed", "error" to "query must not be empty")
    }
    progress("Semantic search for \"$query\"")
    return try {
      val hits =
        runBlocking(Dispatchers.IO) { SemanticSearchService.search(context, query, maxResults) }
      if (hits.isEmpty()) {
        mapOf(
          "status" to "succeeded",
          "result" to "[]",
          "note" to "No indexed matches yet; files may still be indexing in the background.",
        )
      } else {
        mapOf("status" to "succeeded", "result" to SemanticSearchService.toJson(hits))
      }
    } catch (e: Exception) {
      Log.e(TAG, "semantic_search failed", e)
      mapOf("status" to "failed", "error" to (e.message ?: "semantic search failed"))
    }
  }

  /** Executes JavaScript on-device inside an isolated WebView runtime. */
  @Tool(
    description =
      "Execute JavaScript code on-device and return its result or console output. Only the 'javascript' language is supported."
  )
  fun codeInterpreter(
    @ToolParam(description = "The source code to execute.") code: String,
    @ToolParam(description = "The language of the code. Only 'javascript' is supported.")
    language: String,
  ): Map<String, String> {
    val normalized = language.trim().lowercase()
    if (normalized.isNotEmpty() && normalized != "javascript" && normalized != "js") {
      return mapOf(
        "status" to "failed",
        "error" to "Unsupported language '$language'. Only 'javascript' is supported on-device.",
      )
    }
    progress("Running JavaScript in the on-device sandbox")
    val channel =
      executionContext?.actionChannel
        ?: return mapOf("status" to "failed", "error" to "No execution channel available")
    return runBlocking(Dispatchers.Default) {
      try {
        val action = SandboxJsToolAction(code = code)
        channel.send(action)
        val raw =
          withTimeoutOrNull(60_000L) { action.result.await() }
            ?: return@runBlocking mapOf(
              "status" to "failed",
              "error" to "code execution timed out",
            )
        parseJsResult(raw)
      } catch (e: Exception) {
        Log.e(TAG, "code_interpreter failed", e)
        mapOf("status" to "failed", "error" to (e.message ?: "code execution failed"))
      }
    }
  }

  /** Generates an image via the OpenAI-compatible images API and saves it to the sandbox. */
  @Tool(
    description =
      "Generate an image from a text prompt using the OpenAI images API. Requires a one-time API key from the user. Returns the saved file path in the agent sandbox."
  )
  fun imageGeneration(
    @ToolParam(description = "The image generation prompt.") prompt: String,
    @ToolParam(description = "Image size: 1024x1024, 1536x1024, 1024x1536 or auto. Optional.")
    size: String,
  ): Map<String, String> {
    progress("Generating image")
    val channel = executionContext?.actionChannel
    return runBlocking(Dispatchers.IO) {
      try {
        var apiKey = dataStoreRepository.readSecret(IMAGE_KEY_SECRET).orEmpty()
        if (apiKey.isEmpty()) {
          if (channel == null) {
            return@runBlocking mapOf(
              "status" to "failed",
              "error" to "image_generation needs an API key but no UI channel is available",
            )
          }
          val ask =
            AskInfoToolAction(
              dialogTitle = "Image generation API key",
              fieldLabel = "Enter an OpenAI API key (stored on-device) to generate images:",
            )
          channel.send(ask)
          apiKey = ask.result.await()
          if (apiKey.isEmpty()) {
            return@runBlocking mapOf(
              "status" to "failed",
              "error" to "image_generation cancelled: no API key provided",
            )
          }
          dataStoreRepository.saveSecret(IMAGE_KEY_SECRET, apiKey)
        }
        val bytes = ImageGenerationClient.generate(ImageGenConfig(apiKey = apiKey), prompt, size)
        val dir = File(FileSystemHandler.rootDir(context), "images").apply { mkdirs() }
        val file = File(dir, "gen_${System.currentTimeMillis()}.png")
        file.writeBytes(bytes)
        resultImageToShow =
          CallJsSkillResultImage(base64 = Base64.encodeToString(bytes, Base64.NO_WRAP))
        val relative = file.relativeTo(FileSystemHandler.rootDir(context).canonicalFile).path
        mapOf(
          "status" to "succeeded",
          "result" to "Saved generated image to $relative (${bytes.size} bytes)",
        )
      } catch (e: Exception) {
        Log.e(TAG, "image_generation failed", e)
        mapOf("status" to "failed", "error" to (e.message ?: "image generation failed"))
      }
    }
  }

  /** Controls the device UI through the accessibility service (on-device computer use). */
  @Tool(
    description =
      "Control the device like a computer: screenshot, read the UI tree, tap, swipe, type text, press keys, open apps. Pass a JSON action, e.g. {\"action\":\"screenshot\"}, {\"action\":\"tap\",\"x\":100,\"y\":200}, {\"action\":\"ui_tree\"}, {\"action\":\"type\",\"text\":\"hello\"}, {\"action\":\"key\",\"key\":\"back\"}, {\"action\":\"open_app\",\"package\":\"com.android.settings\"}, {\"action\":\"status\"}, {\"action\":\"enable\"}, {\"action\":\"app_info\"}. Requires the user to enable the accessibility service once. This is for controlling the screen, NOT for reading files: for file access use the file intents and request_all_files_access instead. On sideloaded installs the service may be blocked as a 'Restricted setting': call {\"action\":\"app_info\"} and have the user allow restricted settings first."
  )
  fun computerUse(
    @ToolParam(description = "JSON object describing the action, with an 'action' field.")
    action: String,
  ): Map<String, String> {
    progress("Controlling the device")
    return runBlocking(Dispatchers.Default) {
      computerUseController.execute(action, executionContext?.actionChannel)
    }
  }

  /** Lists or calls tools on connected MCP servers (OpenAI hosted MCP equivalent). */
  @Tool(
    description =
      "Hosted MCP: list tools on connected MCP servers, or call one by name. Leave toolName empty to list available tools. Calls use the same user permission flow as run_mcp."
  )
  fun hostedMcp(
    @ToolParam(description = "The MCP tool name to call. Leave empty to list available tools.")
    toolName: String,
    @ToolParam(description = "JSON string of arguments for the tool call. Use '{}' if none.")
    input: String,
  ): Map<String, String> {
    if (toolName.isBlank()) {
      val servers = mcpServersProvider.mcpServers
      val listing = buildString {
        if (servers.isEmpty()) {
          append("No MCP servers are connected.")
        } else {
          for (server in servers) {
            append("Server '${server.mcpServer.url}':")
            for (tool in server.mcpServer.toolsList) {
              append("\n- ${tool.name}")
            }
            append("\n")
          }
        }
      }
      return mapOf("status" to "succeeded", "result" to listing)
    }
    return runMcpTool.runMcpTool(toolName = toolName, input = input)
  }

  /** Runs a shell command in the virtual sandbox shell. */
  @Tool(
    description =
      "Run a shell command in the agent file sandbox. Android has no OS shell for apps, so this is a virtual shell supporting: pwd ls cd cat head tail echo touch mkdir cp mv rm grep find wc stat, with > and >> redirection. The working directory persists between calls."
  )
  fun localShell(
    @ToolParam(description = "The shell command to run, e.g. 'ls -la' or 'cat notes/todo.txt'.")
    command: String,
  ): Map<String, String> {
    progress("Running shell command")
    return try {
      val output = runBlocking(Dispatchers.IO) { shell.execute(command) }
      mapOf("status" to "succeeded", "result" to output.ifEmpty { "(no output)" })
    } catch (e: Exception) {
      Log.e(TAG, "local_shell failed", e)
      mapOf("status" to "failed", "error" to (e.message ?: "shell command failed"))
    }
  }

  /** Lists installed apps through PackageManager (name + package name). */
  @Tool(
    description =
      "List the apps installed on this device, returning each app's display name and package name plus a total count. Use to answer what apps are installed, check whether a specific app is present, find a package name, or count apps. No user permission prompt is needed."
  )
  fun listApps(
    @ToolParam(
      description =
        "Optional filter text matched against app name or package name. Empty string lists all apps."
    )
    query: String,
    @ToolParam(
      description =
        "'true' = only launchable apps (with a launcher icon); 'false' = every installed package. Use 'true' if not specified."
    )
    launchableOnly: String,
  ): Map<String, String> {
    progress("Listing installed apps")
    return try {
      val apps =
        InstalledApps.list(context, query, launchableOnly.trim().lowercase() != "false")
      mapOf(
        "status" to "succeeded",
        "result" to InstalledApps.toJson(apps),
        "count" to apps.size.toString(),
      )
    } catch (e: Exception) {
      Log.e(TAG, "list_apps failed", e)
      mapOf("status" to "failed", "error" to (e.message ?: "list apps failed"))
    }
  }

  private fun parseJsResult(raw: String): Map<String, String> {
    return try {
      val json = JSONObject(raw)
      val error = json.optString("error", "")
      if (error.isNotEmpty()) {
        mapOf("status" to "failed", "error" to error)
      } else {
        mapOf("status" to "succeeded", "result" to json.optString("result", ""))
      }
    } catch (e: Exception) {
      mapOf("status" to "succeeded", "result" to raw)
    }
  }

  private fun progress(label: String) {
    runBlocking(Dispatchers.Default) {
      executionContext
        ?.actionChannel
        ?.send(SkillProgressToolAction(label = label, inProgress = true))
    }
  }
}