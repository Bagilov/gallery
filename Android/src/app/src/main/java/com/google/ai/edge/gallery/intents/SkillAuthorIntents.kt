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
import android.util.Log
import com.google.ai.edge.gallery.proto.Skill
import com.google.ai.edge.gallery.selfimprove.SelfImprovementManager
import com.google.ai.edge.gallery.skills.SkillManager
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Hilt entry point for programmatic skill authoring from intents. */
@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
interface SkillManagerEntryPoint {
  fun skillManager(): SkillManager
}

@JsonClass(generateAdapter = true)
data class SaveSkillParams(
  val name: String,
  val description: String = "",
  val instructions: String = "",
  val overwrite: Boolean = false,
)

@JsonClass(generateAdapter = true) data class SkillNameParams(val name: String)

/** Stored copy of a skill's previous description/instructions (for [SkillAuthorIntents.rollback]). */
@JsonClass(generateAdapter = true)
data class SkillBackup(
  val savedAtMs: Long,
  val description: String,
  val instructions: String,
)

/**
 * Self-improvement intents for the agent's own skills: `list_skills` lists skills with type and
 * selection state, `save_skill` creates a custom skill or updates an existing one (previous version
 * is backed up first; built-in skills are read-only) and `rollback_skill` restores the newest
 * backup. Saved skills are selected immediately, so `load_skill` picks them up in the same session.
 */
object SkillAuthorIntents {
  private const val TAG = "AGSkillAuthorIntents"
  const val MAX_NAME_CHARS = 64
  const val MAX_DESCRIPTION_CHARS = 500
  const val MAX_INSTRUCTIONS_CHARS = 20_000
  private const val BACKUP_DIR = "skill_backups"
  private val moshi = Moshi.Builder().build()

  /** Lists all skills: name, built-in/custom, selected/disabled and description. */
  fun list(context: Context): String {
    val skills = manager(context).skills.value
    if (skills.isEmpty()) return "no skills"
    return skills.joinToString("\n") { skill ->
      val kind = if (skill.builtIn) "built-in" else "custom"
      val state = if (skill.selected) "selected" else "disabled"
      "- ${skill.name} [$kind, $state]: ${skill.description}"
    }
  }

  /** Pure validation for save_skill; returns an error message or null when valid. */
  internal fun validate(name: String, description: String, instructions: String): String? =
    when {
      name.isBlank() || name.length > MAX_NAME_CHARS ->
        "name is required and must be at most $MAX_NAME_CHARS chars"
      instructions.isBlank() -> "instructions are empty"
      instructions.length > MAX_INSTRUCTIONS_CHARS ->
        "instructions too long (${instructions.length} > $MAX_INSTRUCTIONS_CHARS chars)"
      description.length > MAX_DESCRIPTION_CHARS ->
        "description too long (${description.length} > $MAX_DESCRIPTION_CHARS chars)"
      else -> null
    }

  /** Creates or updates a custom skill; backs up the previous version before overwriting. */
  suspend fun save(context: Context, parameters: String): String {
    val params =
      parse(SaveSkillParams::class.java, parameters)
        ?: return "failed: invalid save_skill parameters"
    val name = params.name.trim()
    validate(name, params.description, params.instructions)?.let { return "failed: $it" }
    val manager = manager(context)
    val existing = manager.getSkill(name)
    if (existing != null && existing.builtIn) {
      return "failed: '${existing.name}' is a built-in skill and cannot be modified"
    }
    if (existing != null && !params.overwrite) {
      return "failed: skill '${existing.name}' already exists; pass overwrite=true to update it"
    }
    val index =
      if (existing == null) {
        -1
      } else {
        manager.skills.value.indexOfFirst { it.name == existing.name }
      }
    if (existing != null) {
      runCatching { backup(context, existing) }.onFailure { Log.w(TAG, "backup failed", it) }
    }
    // Every save is an improvement transaction: baseline snapshot -> apply -> observe. Repeated
    // action failures or a crash during observation roll the custom skills back automatically.
    val tx =
      SelfImprovementManager.begin(
        context,
        description = "save_skill ${existing?.name ?: name}",
        changedSkill = existing?.name ?: name,
      )
    return try {
      val saved =
        manager.saveSkillEdit(
          index = index,
          name = existing?.name ?: name,
          description = params.description.trim(),
          instructions = params.instructions.trim(),
          scriptsContent = emptyMap(),
        )
      SelfImprovementManager.markApplied(context, tx.id)
      val note =
        if (existing == null) {
          "succeeded: created skill '${saved.name}' (selected; call load_skill to use it now)"
        } else {
          "succeeded: updated skill '${saved.name}' (previous version backed up; " +
            "rollback_skill restores it)"
        }
      "$note; improvement ${tx.id} is observing (auto-rollback on failure, improvement_status to check)"
    } catch (e: Exception) {
      Log.e(TAG, "save_skill failed", e)
      SelfImprovementManager.rollback(context, "save_skill failed")
      "failed: ${e.message ?: e.javaClass.simpleName}"
    }
  }

  /** Restores the newest backup of a custom skill and consumes it. */
  suspend fun rollback(context: Context, parameters: String): String {
    val params =
      parse(SkillNameParams::class.java, parameters)
        ?: return "failed: invalid rollback_skill parameters"
    val manager = manager(context)
    val existing =
      manager.getSkill(params.name.trim())
        ?: return "failed: skill not found: ${params.name}"
    if (existing.builtIn) return "failed: built-in skills cannot be rolled back"
    val backups = backups(context, existing.name)
    if (backups.isEmpty()) return "failed: no backup for '${existing.name}'"
    val latest = backups.last()
    val backup = parse(SkillBackup::class.java, latest.readText())
      ?: return "failed: backup is corrupt"
    val index = manager.skills.value.indexOfFirst { it.name == existing.name }
    return try {
      manager.saveSkillEdit(
        index = index,
        name = existing.name,
        description = backup.description,
        instructions = backup.instructions,
        scriptsContent = emptyMap(),
      )
      latest.delete()
      "succeeded: rolled back skill '${existing.name}' to version from ${formatTime(backup.savedAtMs)}"
    } catch (e: Exception) {
      Log.e(TAG, "rollback_skill failed", e)
      "failed: ${e.message ?: e.javaClass.simpleName}"
    }
  }

  internal fun backupFileName(nowMs: Long): String = "$nowMs.json"

  private fun backup(context: Context, skill: Skill) {
    val dir = File(File(context.filesDir, BACKUP_DIR), safeDir(skill.name))
    dir.mkdirs()
    val backup =
      SkillBackup(
        savedAtMs = System.currentTimeMillis(),
        description = skill.description,
        instructions = skill.instructions,
      )
    File(dir, backupFileName(backup.savedAtMs)).writeText(moshi.adapter(SkillBackup::class.java).toJson(backup))
  }

  private fun backups(context: Context, name: String): List<File> {
    val dir = File(File(context.filesDir, BACKUP_DIR), safeDir(name))
    return (dir.listFiles { f -> f.isFile && f.extension == "json" } ?: emptyArray())
      .sortedBy { it.name }
  }

  private fun safeDir(name: String): String = name.replace(Regex("[^A-Za-z0-9_.-]"), "_")

  private fun formatTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))

  private fun manager(context: Context): SkillManager =
    EntryPointAccessors.fromApplication(
        context.applicationContext,
        SkillManagerEntryPoint::class.java,
      )
      .skillManager()

  private fun <T> parse(type: Class<T>, json: String): T? =
    try {
      moshi.adapter(type).fromJson(json)
    } catch (e: Exception) {
      Log.e(TAG, "failed to parse $json", e)
      null
    }
}
