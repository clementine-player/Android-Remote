package de.qspool.clementineremote.backend.sync

import androidx.annotation.WorkerThread
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEdit
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEditKind
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEditOutcome
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEditResult
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncRefresh
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncRuleState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncSourceKind

/** What applying changes from Clementine did. */
data class AppliedEdits(
    /** One for each change, in order, for REPORT_SYNC_EDITS_RESULT. */
    val results: List<SyncEditResult>,
    /** The rules removed, whose songs may now be unwanted. */
    val removed: List<SyncRule>,
    /** Whether a rule was added or changed, so there's something to sync. */
    val needsSync: Boolean,
)

/**
 * Applies [edits], changes to the rules for the Clementine [serverId] made there (SYNC_EDITS), in
 * order. A change Clementine made to a rule that has changed on the phone since isn't applied,
 * and a change answered before gets the same answer and isn't applied again. [now] is Unix
 * milliseconds.
 */
@WorkerThread
fun applySyncEdits(store: SyncStore, serverId: String, edits: List<SyncEdit>, now: Long): AppliedEdits {
    val results = ArrayList<SyncEditResult>(edits.size)
    val removed = ArrayList<SyncRule>()
    var needsSync = false
    for (edit in edits) {
        val answered = if (edit.editId.isEmpty()) null else store.appliedEdit(serverId, edit.editId)
        val answer = answered ?: applyEdit(store, serverId, edit).also { applied ->
            if (applied.outcome == SyncEditOutcome.SYNC_EDIT_OUTCOME_APPLIED) {
                when (edit.kind) {
                    SyncEditKind.SYNC_EDIT_KIND_REMOVE_RULE -> applied.removedRule?.let(removed::add)
                    else -> needsSync = true
                }
            }
            if (edit.editId.isNotEmpty()) {
                store.rememberEdit(serverId, edit.editId, AppliedEdit(applied.outcome, applied.ruleId), now)
            }
        }.let { AppliedEdit(it.outcome, it.ruleId) }
        results.add(
            SyncEditResult.newBuilder()
                .setEditId(edit.editId)
                .setOutcome(answer.outcome)
                .apply { if (answer.ruleId.isNotEmpty()) setRuleId(answer.ruleId) }
                .build()
        )
    }
    return AppliedEdits(results, removed, needsSync)
}

private class Applied(
    val outcome: SyncEditOutcome,
    val ruleId: String = "",
    val removedRule: SyncRule? = null,
)

private fun applyEdit(store: SyncStore, serverId: String, edit: SyncEdit): Applied {
    if (edit.editId.isEmpty()) return Applied(SyncEditOutcome.SYNC_EDIT_OUTCOME_REFUSED)
    return when (edit.kind) {
        SyncEditKind.SYNC_EDIT_KIND_ADD_RULE -> add(store, serverId, edit.rule)
        SyncEditKind.SYNC_EDIT_KIND_CHANGE_RULE -> {
            val rule = store.ruleByRuleId(serverId, edit.ruleId)
            when {
                rule == null -> Applied(SyncEditOutcome.SYNC_EDIT_OUTCOME_RULE_GONE)
                rule.revision != edit.baseRevision ->
                    Applied(SyncEditOutcome.SYNC_EDIT_OUTCOME_CHANGED_ON_CLIENT, rule.ruleId)
                !edit.hasRule() -> Applied(SyncEditOutcome.SYNC_EDIT_OUTCOME_REFUSED, rule.ruleId)
                else -> {
                    store.updateRule(rule.withSettingsOf(edit.rule))
                    Applied(SyncEditOutcome.SYNC_EDIT_OUTCOME_APPLIED, rule.ruleId)
                }
            }
        }
        SyncEditKind.SYNC_EDIT_KIND_REMOVE_RULE -> {
            val rule = store.ruleByRuleId(serverId, edit.ruleId)
            when {
                rule == null -> Applied(SyncEditOutcome.SYNC_EDIT_OUTCOME_RULE_GONE)
                rule.revision != edit.baseRevision ->
                    Applied(SyncEditOutcome.SYNC_EDIT_OUTCOME_CHANGED_ON_CLIENT, rule.ruleId)
                else -> {
                    store.removeRule(rule.id)
                    Applied(SyncEditOutcome.SYNC_EDIT_OUTCOME_APPLIED, rule.ruleId, rule)
                }
            }
        }
        else -> Applied(SyncEditOutcome.SYNC_EDIT_OUTCOME_REFUSED)
    }
}

private fun add(store: SyncStore, serverId: String, state: SyncRuleState): Applied {
    if (state.sourceId.isEmpty() || state.title.isEmpty() ||
        state.kind == SyncSourceKind.SYNC_SOURCE_KIND_UNSPECIFIED
    ) {
        return Applied(SyncEditOutcome.SYNC_EDIT_OUTCOME_REFUSED)
    }
    val kept = store.rules(serverId)
    kept.firstOrNull { it.sourceId == state.sourceId }?.let {
        return Applied(SyncEditOutcome.SYNC_EDIT_OUTCOME_ALREADY_KEPT, it.ruleId)
    }
    val rule = SyncRule(
        serverId = serverId,
        sourceId = state.sourceId,
        title = state.title,
        kind = state.kind,
        refreshPolicy = defaultRefresh(state.kind),
        position = (kept.maxOfOrNull { it.position } ?: -1) + 1,
    ).withSettingsOf(state)
    val id = store.addRule(rule)
    return Applied(SyncEditOutcome.SYNC_EDIT_OUTCOME_APPLIED, store.rule(id)?.ruleId.orEmpty())
}

/** As the phone makes rules for each kind of source ([SyncSources]). */
private fun defaultRefresh(kind: SyncSourceKind): RefreshPolicy = when (kind) {
    SyncSourceKind.SYNC_SOURCE_KIND_PLAYLIST, SyncSourceKind.SYNC_SOURCE_KIND_SMART_PLAYLIST ->
        RefreshPolicy.ON_CONNECT
    else -> RefreshPolicy.NEVER
}

/** This rule with how [state] says to refresh it and how much to keep, where it says. */
private fun SyncRule.withSettingsOf(state: SyncRuleState): SyncRule = copy(
    refreshPolicy = if (state.hasRefresh()) state.refresh.toPolicy() ?: refreshPolicy else refreshPolicy,
    refreshIntervalHours = if (state.hasRefreshIntervalHours()) state.refreshIntervalHours else refreshIntervalHours,
    refreshAfterPercent = if (state.hasRefreshAfterPercent()) state.refreshAfterPercent else refreshAfterPercent,
    limitItems = if (state.hasLimitItems()) state.limitItems else limitItems,
    limitBytes = if (state.hasLimitBytes()) state.limitBytes else limitBytes,
)

private fun SyncRefresh.toPolicy(): RefreshPolicy? = when (this) {
    SyncRefresh.SYNC_REFRESH_NEVER -> RefreshPolicy.NEVER
    SyncRefresh.SYNC_REFRESH_ON_CONNECT -> RefreshPolicy.ON_CONNECT
    SyncRefresh.SYNC_REFRESH_INTERVAL -> RefreshPolicy.INTERVAL
    SyncRefresh.SYNC_REFRESH_AFTER_LISTENING -> RefreshPolicy.AFTER_LISTENING
    else -> null
}
