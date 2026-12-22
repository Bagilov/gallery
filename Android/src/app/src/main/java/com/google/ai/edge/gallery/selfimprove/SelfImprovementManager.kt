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

import android.content.Context
import android.util.Log
import com.google.ai.edge.gallery.intents.SkillManagerEntryPoint
import com.google.ai.edge.gallery.proto.Skill
import com.google.ai.edge.gallery.skills.SkillManager
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking

/**
 * Self-improvement manager (MVP): wraps agent-authored skill changes into a transaction
 * (baseline snapshot -> apply -> observe -> commit/rollback). While observing, repeated failed
 * actions or a process crash trigger a rollback of custom skills to the baseline; a healthy
 * sequence of actions (or a clean startup after the observation window) commits the change.
 * State lives in `filesDir/self_improvement/` and survives process death (startup recovery).
 */
object SelfImprovementManager {
  private const val TAG = "AGSelfImprovement"
  const val FAILURES_TO_ROLLBACK: Int = 3
  const val SUCCESSES_TO_COMMIT: Int = 5
  const val OBSERVATION_MS: Long = 15 * 60_000L
  private const val DIR = "self_improvement"
  private const val TX_FILE = "transaction.json"
  private const val JOURNAL_FILE = "journal.txt"

  private val SELF_ACTIONS: Set<String> =
    setOf(
      "improvement_status",
      "commit_improvement",
      "rollback_improvement",
      "list_skills",
      "recent_actions",
    )
  private val lock = Any()
  private val moshi = Moshi.Builder().build()
  private val txAdapter = moshi.adapter(ImprovementTransaction::class.java)
  private val snapshotType = Types.newParameterizedType(List::class.java, SkillSnapshotEntry::class.java)
  private val snapshotAdapter: com.squareup.moshi.JsonAdapter<List<SkillSnapshotEntry>> =
    moshi.adapter(snapshotType)

  /** Current (observing/applying) or last recorded improvement transaction. */
  fun current(context: Context): ImprovementTransaction? = synchronized(lock) { readTx(context) }

  /**
   * Starts an improvement transaction with a baseline snapshot of custom skills, or returns the
   * existing observing transaction (keeping its original baseline so a rollback reverts every
   * change made during observation).
   */
  fun begin(context: Context, description: String, changedSkill: String): ImprovementTransaction =
    synchronized(lock) {
      val existing = readTx(context)
      if (existing != null && existing.status == ImprovementStatus.OBSERVING) {
        return existing
      }
      val baseline = captureCustom(context)
      val id = "tx_" + UUID.randomUUID().toString().take(8)
      val snapshotName = "snapshot_$id.json"
      File(dir(context), snapshotName).writeText(snapshotAdapter.toJson(baseline))
      val tx =
        ImprovementTransaction(
          id = id,
          status = ImprovementStatus.APPLYING,
          description = description,
          baselineFile = snapshotName,
          changedSkill = changedSkill,
          createdAt = System.currentTimeMillis(),
        )
      writeTx(context, tx)
      journal(context, tx.id, "begin", description)
      Log.i(TAG, "begin ${tx.id}: $description")
      tx
    }

  /** Marks the change as applied and starts the observation window. */
  fun markApplied(context: Context, txId: String) {
    synchronized(lock) {
      val tx = readTx(context) ?: return
      if (tx.id != txId) return
      writeTx(
        context,
        tx.copy(status = ImprovementStatus.OBSERVING, appliedAt = System.currentTimeMillis()),
      )
      journal(context, tx.id, "applied", tx.description)
    }
  }

  /** Records one executed action while observing; commits or rolls back on thresholds. */
  fun recordActionResult(context: Context, action: String, result: String) {
    if (action in SELF_ACTIONS) return
    synchronized(lock) {
      val tx = readTx(context) ?: return
      if (tx.status != ImprovementStatus.OBSERVING) return
      val failed = result.startsWith("failed") || result.startsWith("error")
      val next =
        if (failed) {
          tx.copy(consecutiveFailures = tx.consecutiveFailures + 1)
        } else {
          tx.copy(successfulActions = tx.successfulActions + 1, consecutiveFailures = 0)
        }
      when {
        next.consecutiveFailures >= FAILURES_TO_ROLLBACK ->
          rollbackLocked(
            context,
            next,
            "rollback: $FAILURES_TO_ROLLBACK consecutive failed actions (last: $action)",
          )
        next.successfulActions >= SUCCESSES_TO_COMMIT ->
          commitLocked(next, context, "auto-commit: $SUCCESSES_TO_COMMIT successful actions")
        else -> writeTx(context, next)
      }
    }
  }

  /** Records that the process crashed (called from the uncaught-exception handler). */
  fun recordCrash(context: Context) {
    synchronized(lock) {
      val tx = readTx(context) ?: return
      if (tx.status == ImprovementStatus.OBSERVING || tx.status == ImprovementStatus.APPLYING) {
        writeTx(context, tx.copy(crashObserved = true))
        journal(context, tx.id, "crash", "uncaught exception")
      }
    }
  }

  /**
   * Called from Application.onCreate: rolls back transactions interrupted during apply or
   * observing that saw a crash, and commits observing transactions whose clean observation window
   * has elapsed.
   */
  fun recoverOnStartup(context: Context) {
    synchronized(lock) {
      val tx = readTx(context) ?: return
      if (tx.status != ImprovementStatus.APPLYING && tx.status != ImprovementStatus.OBSERVING) {
        return
      }
      // Skills are not loaded yet at Application.onCreate: load them so the restore plan sees the
      // persisted custom skills (including any skill added by the improvement).
      runCatching { runBlocking { manager(context).loadSkills(emptySet()) } }
        .onFailure { Log.w(TAG, "loadSkills during recovery failed", it) }
      when (tx.status) {
        ImprovementStatus.APPLYING ->
          rollbackLocked(context, tx, "rollback: process died during apply")
        ImprovementStatus.OBSERVING -> {
          if (tx.crashObserved) {
            rollbackLocked(context, tx, "rollback: process crashed during observation")
          } else if (System.currentTimeMillis() - tx.appliedAt >= OBSERVATION_MS) {
            commitLocked(tx, context, "auto-commit: observation window passed")
          }
        }
        else -> Unit
      }
    }
  }

  /** Commits the active improvement; returns a human-readable result. */
  fun commit(context: Context, reason: String): String {
    synchronized(lock) {
      val tx = readTx(context) ?: return "no active improvement"
      if (tx.status != ImprovementStatus.OBSERVING && tx.status != ImprovementStatus.APPLYING) {
        return "no active improvement to commit (status ${tx.status})"
      }
      commitLocked(tx, context, reason.ifBlank { "manual commit" })
    }
    return "succeeded: improvement committed"
  }

  /** Rolls back the active improvement to its baseline; returns a human-readable result. */
  fun rollback(context: Context, reason: String): String {
    synchronized(lock) {
      val tx = readTx(context) ?: return "no active improvement"
      if (tx.status != ImprovementStatus.OBSERVING && tx.status != ImprovementStatus.APPLYING) {
        return "no active improvement to roll back (status ${tx.status})"
      }
      rollbackLocked(context, tx, reason.ifBlank { "manual rollback" })
    }
    return "succeeded: improvement rolled back"
  }

  /** One-line status of the current/last improvement. */
  fun status(context: Context): String {
    val tx = synchronized(lock) { readTx(context) } ?: return "no self-improvement recorded"
    return buildString {
      append("id=${tx.id} status=${tx.status} skill=${tx.changedSkill.ifEmpty { "-" }}")
      append(" description=\"${tx.description}\"")
      append(" successes=${tx.successfulActions} consecutiveFailures=${tx.consecutiveFailures}")
      append(" crashObserved=${tx.crashObserved}")
      if (tx.outcomeReason.isNotEmpty()) append(" reason=\"${tx.outcomeReason}\"")
    }
  }

  private fun commitLocked(tx: ImprovementTransaction, context: Context, reason: String) {
    writeTx(
      context,
      tx.copy(
        status = ImprovementStatus.COMMITTED,
        committedAt = System.currentTimeMillis(),
        outcomeReason = reason,
      ),
    )
    journal(context, tx.id, "commit", reason)
    Log.i(TAG, "commit ${tx.id}: $reason")
  }

  private fun rollbackLocked(context: Context, tx: ImprovementTransaction, reason: String) {
    val restored = runCatching { restoreBaseline(context, tx) }
    val outcome = if (restored.isSuccess) "restored" else "failed: ${restored.exceptionOrNull()?.message}"
    writeTx(
      context,
      tx.copy(
        status = ImprovementStatus.ROLLED_BACK,
        rolledBackAt = System.currentTimeMillis(),
        outcomeReason = "$reason ($outcome)",
      ),
    )
    journal(context, tx.id, "rollback", "$reason ($outcome)")
    Log.i(TAG, "rollback ${tx.id}: $reason ($outcome)")
  }

  private fun captureCustom(context: Context): List<SkillSnapshotEntry> =
    manager(context).skills.value.filter { !it.builtIn }.map { it.toSnapshot() }

  private fun restoreBaseline(context: Context, tx: ImprovementTransaction) {
    val baselineFile = File(dir(context), tx.baselineFile)
    val baseline =
      snapshotAdapter.fromJson(baselineFile.readText()) ?: error("baseline snapshot unreadable")
    val manager = manager(context)
    val current = manager.skills.value.filter { !it.builtIn }.map { it.toSnapshot() }
    val plan = planRestore(baseline, current)
    runBlocking {
      if (plan.deleteNames.isNotEmpty()) manager.deleteSkills(plan.deleteNames.toSet())
      for (entry in plan.upsert) {
        val index = manager.skills.value.indexOfFirst { it.name == entry.name }
        manager.saveSkillEdit(
          index = index,
          name = entry.name,
          description = entry.description,
          instructions = entry.instructions,
          scriptsContent = emptyMap(),
        )
      }
    }
  }

  private fun writeTx(context: Context, tx: ImprovementTransaction) {
    txFile(context).writeText(txAdapter.toJson(tx))
  }

  private fun readTx(context: Context): ImprovementTransaction? {
    val file = txFile(context)
    if (!file.exists()) return null
    return runCatching { txAdapter.fromJson(file.readText()) }.getOrNull()
  }

  private fun journal(context: Context, txId: String, event: String, detail: String) {
    runCatching {
      journalFile(context).appendText(
        "${System.currentTimeMillis()}\t$txId\t$event\t${detail.replace('\n', ' ')}\n"
      )
    }
  }

  private fun dir(context: Context): File = File(context.filesDir, DIR).apply { mkdirs() }
  private fun txFile(context: Context): File = File(dir(context), TX_FILE)
  private fun journalFile(context: Context): File = File(dir(context), JOURNAL_FILE)
  private fun Skill.toSnapshot(): SkillSnapshotEntry =
    SkillSnapshotEntry(name, description, instructions, selected)

  private fun manager(context: Context): SkillManager =
    EntryPointAccessors.fromApplication(
        context.applicationContext,
        SkillManagerEntryPoint::class.java,
      )
      .skillManager()
}
