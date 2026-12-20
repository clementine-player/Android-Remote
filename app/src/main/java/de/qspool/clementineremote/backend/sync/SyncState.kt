package de.qspool.clementineremote.backend.sync

import androidx.annotation.WorkerThread
import com.google.protobuf.InvalidProtocolBufferException
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestReportSyncState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SongMetadata
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncItemHold
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncItemState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncRefresh
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncRuleState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncStorage

/**
 * What the phone keeps from the Clementine [serverId], as REPORT_SYNC_STATE tells it: its rules
 * in their order with the songs each keeps, every song kept, and the space. [freeBytes] is free
 * where songs are kept, or negative if unknown.
 */
@WorkerThread
fun syncState(store: SyncStore, serverId: String, freeBytes: Long): RequestReportSyncState {
    val state = RequestReportSyncState.newBuilder()
    for (rule in store.rules(serverId)) {
        val songs = store.ruleItems(rule.id)
        state.addRules(
            SyncRuleState.newBuilder()
                .setRuleId(rule.ruleId)
                .setRevision(rule.revision)
                .setSourceId(rule.sourceId)
                .setTitle(rule.title)
                .setKind(rule.kind)
                .setRefresh(rule.refreshPolicy.toProto())
                .setRefreshIntervalHours(rule.refreshIntervalHours)
                .setRefreshAfterPercent(rule.refreshAfterPercent)
                .setLimitItems(rule.limitItems)
                .setLimitBytes(rule.limitBytes)
                .apply { if (rule.lastSyncedAt > 0) setLastSyncedMsec(rule.lastSyncedAt) }
                .addAllItemKeys(songs.map { it.itemKey })
        )
    }
    var usedBytes = 0L
    for (item in store.items(serverId)) {
        usedBytes += item.sizeBytes
        state.addItems(
            SyncItemState.newBuilder()
                .setItemKey(item.itemKey)
                .setVersion(item.version)
                .setSizeBytes(item.sizeBytes)
                .setHold(if (item.pinned) SyncItemHold.SYNC_ITEM_HOLD_PINNED else SyncItemHold.SYNC_ITEM_HOLD_RULES)
                .apply {
                    // Clementine looks up its own library's songs; the rest it can't, so they
                    // say what they are.
                    if (!item.itemKey.startsWith(LIBRARY_ITEM_PREFIX)) metadata(item)?.let { setSong(it) }
                }
        )
    }
    state.setStorage(
        SyncStorage.newBuilder()
            .setUsedBytes(usedBytes)
            .apply { if (freeBytes >= 0) setFreeBytes(freeBytes) }
    )
    return state.build()
}

private const val LIBRARY_ITEM_PREFIX = "library/"

private fun metadata(item: SyncedItem): SongMetadata? =
    try {
        SongMetadata.parseFrom(item.metadata)
    } catch (e: InvalidProtocolBufferException) {
        null
    }

internal fun RefreshPolicy.toProto(): SyncRefresh = when (this) {
    RefreshPolicy.NEVER -> SyncRefresh.SYNC_REFRESH_NEVER
    RefreshPolicy.ON_CONNECT -> SyncRefresh.SYNC_REFRESH_ON_CONNECT
    RefreshPolicy.INTERVAL -> SyncRefresh.SYNC_REFRESH_INTERVAL
    RefreshPolicy.AFTER_LISTENING -> SyncRefresh.SYNC_REFRESH_AFTER_LISTENING
}
