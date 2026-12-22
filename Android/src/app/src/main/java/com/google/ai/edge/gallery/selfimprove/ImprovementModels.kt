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

package com.google.ai.edge.gallery.selfimprove

import com.squareup.moshi.JsonClass

/** Snapshot of one custom skill (built-in skills are never part of improvement state). */
@JsonClass(generateAdapter = true)
data class SkillSnapshotEntry(
  val name: String,
  val description: String,
  val instructions: String,
  val selected: Boolean,
)

/** Lifecycle of one improvement transaction. */
object ImprovementStatus {
  const val APPLYING = "applying"
  const val OBSERVING = "observing"
  const val COMMITTED = "committed"
  const val ROLLED_BACK = "rolled_back"
}

/**
 * Persistent state of the current/last improvement: baseline snapshot, health counters and the
 * outcome. Survives process death so [SelfImprovementManager.recoverOnStartup] can finish or roll
 * back an interrupted transaction.
 */
@JsonClass(generateAdapter = true)
data class ImprovementTransaction(
  val id: String,
  val status: String,
  val description: String,
  val baselineFile: String,
  val changedSkill: String,
  val createdAt: Long,
  val appliedAt: Long = 0L,
  val successfulActions: Int = 0,
  val consecutiveFailures: Int = 0,
  val crashObserved: Boolean = false,
  val committedAt: Long = 0L,
  val rolledBackAt: Long = 0L,
  val outcomeReason: String = "",
)

/** How to turn the current custom skills back into a baseline snapshot. */
@JsonClass(generateAdapter = true)
data class RestoreAction(
  val deleteNames: List<String>,
  val upsert: List<SkillSnapshotEntry>,
)

/**
 * Pure diff used by rollback: skills missing from [baseline] are deleted, skills whose
 * description/instructions differ (or that are missing) are restored from [baseline].
 */
fun planRestore(
  baseline: List<SkillSnapshotEntry>,
  currentCustom: List<SkillSnapshotEntry>,
): RestoreAction {
  val baselineByName = baseline.associateBy { it.name }
  val currentByName = currentCustom.associateBy { it.name }
  val deleteNames = currentByName.keys.filter { it !in baselineByName }.sorted()
  val upsert =
    baseline.filter { entry ->
      val current = currentByName[entry.name]
      current == null ||
        current.description != entry.description ||
        current.instructions != entry.instructions
    }
  return RestoreAction(deleteNames = deleteNames, upsert = upsert)
}
