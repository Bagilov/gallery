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

import com.google.ai.edge.gallery.intents.resolveWithinRoot
import java.io.File

/**
 * A virtual shell over the agent file sandbox, backing the `local_shell` tool. Android apps cannot
 * spawn a real OS shell, so this implements the common file commands directly on the sandbox:
 * pwd, ls, cd, cat, head, tail, echo, touch, mkdir, cp, mv, rm, grep, find, wc, stat.
 *
 * The working directory persists across calls. Every path is canonicalized and confined to the
 * sandbox root; `>` and `>>` output redirection are supported.
 */
class SandboxShell(root: File) {
  private val root: File = root.canonicalFile
  private var cwd: File = this.root

  /** Executes one command line and returns its textual output (or an error message). */
  fun execute(commandLine: String): String {
    val tokens = tokenize(commandLine)
    if (tokens.isEmpty()) return ""
    val redirectIndex = tokens.indexOfFirst { it == ">" || it == ">>" }
    val args = if (redirectIndex >= 0) tokens.subList(0, redirectIndex) else tokens
    if (args.isEmpty()) return "error: missing command before redirection"
    val output =
      try {
        runCommand(args[0].lowercase(), args.drop(1))
      } catch (e: Exception) {
        return "error: ${e.message}"
      }
    val capped = if (output.length > MAX_OUTPUT_CHARS) output.take(MAX_OUTPUT_CHARS) else output
    if (redirectIndex >= 0) {
      val target = tokens.getOrNull(redirectIndex + 1) ?: return "error: missing redirection target"
      val file = resolve(target)
      if (file.isDirectory) return "error: redirection target is a directory: $target"
      file.parentFile?.mkdirs()
      if (tokens[redirectIndex] == ">>") file.appendText(capped) else file.writeText(capped)
      return ""
    }
    return capped
  }

  /** Current working directory relative to the sandbox root. */
  fun pwd(): String = if (cwd == root.canonicalFile) "/" else "/" + cwd.relativeTo(root).path

  private fun runCommand(command: String, args: List<String>): String =
    when (command) {
      "pwd" -> pwd()
      "help" -> HELP
      "ls" -> ls(args)
      "cd" -> cd(args)
      "cat" -> args.joinToString("") { resolveFile(it).readText() }
      "head" -> sliceLines(args, fromHead = true)
      "tail" -> sliceLines(args, fromHead = false)
      "echo" -> args.joinToString(" ") + "\n"
      "touch" -> args.onEach { resolve(it).apply { parentFile?.mkdirs(); if (!exists()) createNewFile() } }.let { "" }
      "mkdir" -> args.onEach { resolve(it).mkdirs() }.let { "" }
      "cp" -> copy(args, move = false)
      "mv" -> copy(args, move = true)
      "rm" -> rm(args)
      "grep" -> grep(args)
      "find" -> find(args)
      "wc" -> wc(args)
      "stat" -> stat(args)
      else -> "error: unknown command '$command'. Supported: $COMMANDS"
    }

  private fun resolve(path: String): File {
    val trimmed = path.trim()
    val cleaned = trimmed.trimStart('/')
    val base = if (trimmed.startsWith("/")) root else cwd
    return resolveWithinRoot(root, File(base, cleaned).relativeTo(root).path)
  }

  private fun resolveFile(path: String): File {
    val file = resolve(path)
    if (!file.isFile) throw IllegalArgumentException("not a file: $path")
    return file
  }

  private fun ls(args: List<String>): String {
    val target = if (args.isEmpty()) cwd else resolve(args[0])
    if (!target.exists()) throw IllegalArgumentException("no such path: ${args[0]}")
    if (target.isFile) return target.name + "\n"
    return (target.listFiles() ?: emptyArray())
      .sortedBy { it.name.lowercase() }
      .joinToString("\n") { entry ->
        val suffix = if (entry.isDirectory) "/" else ""
        val size = if (entry.isFile) "  ${entry.length()} bytes" else ""
        "${entry.name}$suffix$size"
      }
  }

  private fun cd(args: List<String>): String {
    val target = if (args.isEmpty()) root.canonicalFile else resolve(args[0])
    if (!target.isDirectory) throw IllegalArgumentException("not a directory: ${args[0]}")
    cwd = target
    return ""
  }

  private fun sliceLines(args: List<String>, fromHead: Boolean): String {
    var count = 10
    val paths = mutableListOf<String>()
    var i = 0
    while (i < args.size) {
      if (args[i] == "-n") {
        count = args.getOrNull(i + 1)?.toIntOrNull() ?: throw IllegalArgumentException("-n needs a number")
        i += 2
      } else {
        paths.add(args[i]); i++
      }
    }
    if (paths.isEmpty()) throw IllegalArgumentException("missing file operand")
    return paths.joinToString("") { path ->
      val lines = resolveFile(path).readLines()
      val slice = if (fromHead) lines.take(count) else lines.takeLast(count)
      slice.joinToString("\n", postfix = "\n")
    }
  }

  private fun copy(args: List<String>, move: Boolean): String {
    if (args.size < 2) throw IllegalArgumentException("usage: ${if (move) "mv" else "cp"} <src> <dst>")
    val source = resolve(args[0])
    if (!source.exists()) throw IllegalArgumentException("no such path: ${args[0]}")
    var target = resolve(args[1])
    if (target.isDirectory) target = File(target, source.name)
    if (source.isDirectory) {
      if (!move) throw IllegalArgumentException("cp of directories is not supported; use files")
      source.copyRecursively(target, overwrite = true)
      source.deleteRecursively()
    } else {
      target.parentFile?.mkdirs()
      source.copyTo(target, overwrite = true)
      if (move) source.delete()
    }
    return ""
  }

  private fun rm(args: List<String>): String {
    val recursive = args.contains("-r") || args.contains("-rf")
    val paths = args.filter { !it.startsWith("-") }
    if (paths.isEmpty()) throw IllegalArgumentException("usage: rm [-r] <path...>")
    for (path in paths) {
      val target = resolve(path)
      if (target == root.canonicalFile) throw IllegalArgumentException("refusing to delete the sandbox root")
      if (!target.exists()) throw IllegalArgumentException("no such path: $path")
      if (target.isDirectory && !recursive) throw IllegalArgumentException("is a directory (use -r): $path")
      target.deleteRecursively()
    }
    return ""
  }

  private fun grep(args: List<String>): String {
    val ignoreCase = args.contains("-i")
    val showLines = args.contains("-n")
    val rest = args.filter { it != "-i" && it != "-n" }
    if (rest.size < 2) throw IllegalArgumentException("usage: grep [-i] [-n] <pattern> <file...>")
    val pattern = rest[0]
    val out = StringBuilder()
    for (path in rest.drop(1)) {
      val file = resolveFile(path)
      file.readLines().forEachIndexed { index, line ->
        if (line.contains(pattern, ignoreCase = ignoreCase)) {
          val prefix = if (showLines) "${index + 1}:" else ""
          out.append("${file.name}:$prefix$line\n")
        }
      }
    }
    return out.toString()
  }

  private fun find(args: List<String>): String {
    val nameIndex = args.indexOf("-name")
    val glob = if (nameIndex >= 0) args.getOrNull(nameIndex + 1) else null
    val startArg = args.firstOrNull { !it.startsWith("-") && it != glob }
    val start = if (startArg == null) cwd else resolve(startArg)
    if (!start.exists()) throw IllegalArgumentException("no such path: $startArg")
    val regex = glob?.let { globToRegex(it) }
    return start.walkTopDown()
      .filter { it != start }
      .filter { regex == null || regex.matches(it.name) }
      .map { it.relativeTo(root).path }
      .joinToString("\n")
  }

  private fun wc(args: List<String>): String {
    if (args.isEmpty()) throw IllegalArgumentException("usage: wc <file...>")
    return args.joinToString("\n") { path ->
      val text = resolveFile(path).readText()
      val lines = if (text.isEmpty()) 0 else text.count { it == '\n' } + if (text.endsWith("\n")) 0 else 1
      val words = text.split(Regex("\\s+")).count { it.isNotEmpty() }
      "$lines $words ${text.length} $path"
    }
  }

  private fun stat(args: List<String>): String {
    if (args.isEmpty()) throw IllegalArgumentException("usage: stat <path>")
    val file = resolve(args[0])
    if (!file.exists()) throw IllegalArgumentException("no such path: ${args[0]}")
    val kind = if (file.isDirectory) "directory" else "file"
    return "${file.relativeTo(root).path}: $kind, ${file.length()} bytes"
  }

  companion object {
    private const val MAX_OUTPUT_CHARS = 100_000
    private const val COMMANDS = "pwd ls cd cat head tail echo touch mkdir cp mv rm grep find wc stat"
    private const val HELP =
      "Virtual shell over the agent file sandbox. Commands: $COMMANDS. " +
        "Supports > and >> redirection. Paths are confined to the sandbox."

    /** Splits a command line on whitespace, honoring single and double quotes. */
    internal fun tokenize(commandLine: String): List<String> {
      val tokens = mutableListOf<String>()
      val current = StringBuilder()
      var quote: Char? = null
      for (ch in commandLine) {
        when {
          quote != null -> if (ch == quote) quote = null else current.append(ch)
          ch == '\'' || ch == '"' -> quote = ch
          ch.isWhitespace() -> {
            if (current.isNotEmpty()) {
              tokens.add(current.toString()); current.clear()
            }
          }
          else -> current.append(ch)
        }
      }
      if (current.isNotEmpty()) tokens.add(current.toString())
      return tokens
    }

    internal fun globToRegex(glob: String): Regex {
      val pattern = buildString {
        for (ch in glob) {
          when (ch) {
            '*' -> append(".*")
            '?' -> append('.')
            else -> append(Regex.escape(ch.toString()))
          }
        }
      }
      return Regex(pattern, RegexOption.IGNORE_CASE)
    }
  }
}