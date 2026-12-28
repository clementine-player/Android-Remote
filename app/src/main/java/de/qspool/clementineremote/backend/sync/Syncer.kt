package de.qspool.clementineremote.backend.sync

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.WorkerThread
import androidx.core.content.edit
import de.qspool.clementineremote.App
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.backend.ClementinePlayerConnection
import de.qspool.clementineremote.backend.ClementinePlayerConnection.ConnectionStatus
import de.qspool.clementineremote.backend.RemoteRepository
import de.qspool.clementineremote.backend.downloader.DownloadManager
import de.qspool.clementineremote.backend.downloader.DownloadNetwork
import de.qspool.clementineremote.backend.pairing.PairedConnections
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestReportSyncState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEdit
import de.qspool.clementineremote.backend.streaming.ThisRenderer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A rule, with the songs of it on the phone, and how its last sync went. */
data class KeptRule(
    val rule: SyncRule,
    val songs: Int,
    val bytes: Long,
    /** Null until it syncs while the app runs. */
    val result: RuleResult?,
    /** How far the sync running has got with downloading its songs, if it has started. */
    val downloading: SyncProgress? = null,
)

/** [done] of the [total] songs a sync has to download. */
data class SyncProgress(val done: Int, val total: Int)

/**
 * Syncs the rules for the connected Clementine while the app is connected to it: once when it
 * connects, and when asked ([syncNow]), such as after a rule is made ([keep]) or removed
 * ([remove]), over the networks Download over allows. [SyncWorker] and [PushWorker] sync in the
 * background, over a connection of their own ([syncInBackground]).
 */
object Syncer {

    /** Where syncing stands. */
    data class Status(
        val running: Boolean = false,
        /** The last sync's outcome for each rule, by rule id, until the next one. */
        val results: Map<Long, RuleResult> = emptyMap(),
        /** The last sync couldn't start: there's nowhere to save songs, say. */
        val unavailable: Boolean = false,
        /** The last sync didn't start, because Download over doesn't allow the phone's network. */
        val networkNotAllowed: Boolean = false,
    )

    private val _status = MutableStateFlow(Status())

    @JvmStatic
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _kept = MutableStateFlow<List<KeptRule>>(emptyList())

    /**
     * The rules for the Clementine connected, or the last one, in their order: read again when
     * one is made or removed, and after each sync.
     */
    @JvmStatic
    val kept: StateFlow<List<KeptRule>> = _kept.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Lock hierarchy: syncMutex (outer, held over a sync/cleanup pass) -> storeMutex (inner,
    // short-lived SQLite + _kept snapshot updates only; never held across network/MediaStore I/O).
    private val storeMutex = Mutex()
    private val syncMutex = Mutex()
    // Active sync run's cancelled (ruleId, sourceId) pairs; null when idle so removals while no
    // sync is running cannot linger and match a newly kept rule that reuses a SQLite rowid.
    @Volatile
    private var activeCancelledRules: MutableSet<Pair<Long, String>>? = null
    // Servers awaiting removeUnwantedOutsideLock after rule removal once syncMutex is available.
    private val cleanupServers = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private var job: Job? = null
    private var following: Job? = null
    private var editing: Job? = null
    private var again = false
    private val context: Context get() = App.getApp()
    private var store: SyncStore? = null
    // The rules the sync running is downloading songs for, by rule id.
    private val progress = ConcurrentHashMap<Long, SyncProgress>()

    /** The store for rules and synced songs, opened once. */
    @JvmStatic
    @Synchronized
    fun store(context: Context): SyncStore =
        store ?: SyncStore(context.applicationContext).also { store = it }

    /** Follows the connection the service opens, and syncs when Clementine can. */
    @JvmStatic
    fun attach(connection: ClementinePlayerConnection) {
        // Each connection replaces the last.
        following?.cancel()
        editing?.cancel()
        editing = RemoteRepository.syncEdits
            .onEach { applyEdits(it.editsList) }
            .launchIn(scope)
        // Syncs when Clementine becomes able to, not each time something else about it changes.
        var wasAvailable = false
        var reported = false
        following = RemoteRepository.syncing
            .onEach {
                if (it.supported) {
                    App.getPreferences().edit { putString(SharedPreferencesKeys.SP_SYNC_SERVER_ID, it.serverId) }
                    storeMutex.withLock { readKept() }
                }
                // Once each connection, so Clementine shows what's on the phone even when no
                // sync runs, such as over a network Download over doesn't allow.
                if (it.supported && it.reportsState && !reported) {
                    reported = true
                    reportState()
                }
                if (it.available && !wasAvailable) syncNow(connection)
                wasAvailable = it.available
            }
            .launchIn(scope)
    }

    /** The Clementine the rules shown are for: the one connected, or the last one that synced. */
    private fun serverId(): String =
        RemoteRepository.syncing.value.serverId.ifEmpty {
            App.getPreferences().getString(SharedPreferencesKeys.SP_SYNC_SERVER_ID, null).orEmpty()
        }

    /** Reads the rules again, for [kept], such as when they're first shown. */
    @JvmStatic
    fun refresh() {
        scope.launch { storeMutex.withLock { readKept() } }
    }

    private fun readKept() {
        val serverId = serverId()
        if (serverId.isEmpty()) return
        val store = store(context)
        val results = _status.value.results
        _kept.value = store.rules(serverId).map { rule ->
            val songs = store.ruleItems(rule.id)
            KeptRule(rule, songs.size, songs.sumOf { it.sizeBytes }, results[rule.id], progress[rule.id])
        }
    }

    /** The songs of [ruleId] on this phone, in its order. Reads the disk. */
    @JvmStatic
    @WorkerThread
    fun songs(ruleId: Long): List<KeptSong> {
        val covers = SyncFiles.coversDir(context)
        return store(context).ruleItems(ruleId).map { KeptSong.of(it, covers) }
    }

    /** Every song kept on this phone from this Clementine. Reads the disk. */
    @WorkerThread
    fun allSongs(): List<KeptSong> {
        val serverId = serverId()
        if (serverId.isEmpty()) return emptyList()
        val covers = SyncFiles.coversDir(context)
        return store(context).items(serverId).map { KeptSong.of(it, covers) }
    }

    /**
     * Keeps [rules] on the phone, for the Clementine connected, and syncs them. A rule for a
     * source already kept is left as it is.
     */
    @JvmStatic
    fun keep(rules: List<SyncRule>) {
        scope.launch {
            storeMutex.withLock {
                val store = store(context)
                for (rule in rules) {
                    val kept = store.rules(rule.serverId)
                    if (kept.none { it.sourceId == rule.sourceId }) {
                        store.addRule(
                            rule.copy(position = (kept.maxOfOrNull { it.position } ?: -1) + 1)
                        )
                    }
                }
                readKept()
            }
            syncNow()
        }
    }

    /** Stops keeping a rule, and deletes its songs that nothing else kept has. */
    @JvmStatic
    fun remove(ruleId: Long) {
        scope.launch {
            val serverId = storeMutex.withLock {
                val store = store(context)
                val rule = store.rule(ruleId) ?: return@withLock null
                store.removeRule(ruleId)
                forgetRemovedLocked(rule)
                readKept()
                rule.serverId
            } ?: return@launch
            cleanupServers.add(serverId)
            drainPendingCleanupWhenIdle()
            // When a sync is running, it reports once it's done.
            if (job?.isActive != true) reportState()
        }
    }

    /**
     * After [rule] was removed from the store: the sync running stops downloading for it, and its
     * songs are deleted once no sync is running. Holding [storeMutex].
     */
    private fun forgetRemovedLocked(rule: SyncRule) {
        // Mark rule stopped for the active sync run (if any) and enqueue server cleanup
        // atomically with rule deletion; file deletion runs after storeMutex releases and
        // under syncMutex so an in-flight sync aborts cleanly first and UI reads aren't
        // stalled on MediaStore I/O.
        activeCancelledRules?.add(rule.id to rule.sourceId)
        cleanupServers.add(rule.serverId)
        _status.update { it.copy(results = it.results - rule.id) }
    }

    /**
     * Applies changes to the rules made in the Clementine connected, answers them, and tells it
     * what the phone keeps now. Then syncs, if a rule was added or changed.
     */
    private suspend fun applyEdits(edits: List<SyncEdit>) {
        val syncing = RemoteRepository.syncing.value
        if (!syncing.supported || !syncing.takesEdits || edits.isEmpty()) return
        val applied = applyToStore(syncing.serverId, edits) ?: return
        RemoteRepository.send(ClementineMessage(ClementineSyncConnection.syncEditsResultMessage(applied.results)))
        drainPendingCleanupWhenIdle()
        // When a sync is running, or one is about to, it reports once it's done.
        if (job?.isActive != true) reportState()
        if (applied.needsSync) syncNow()
    }

    /**
     * Applies changes to the rules for [serverId] made there, for the answer to it. Null if the
     * store fails: unanswered, Clementine sends them again next time.
     */
    private suspend fun applyToStore(serverId: String, edits: List<SyncEdit>): AppliedEdits? = try {
        storeMutex.withLock {
            val applied = applySyncEdits(store(context), serverId, edits, System.currentTimeMillis())
            applied.removed.forEach(::forgetRemovedLocked)
            readKept()
            applied
        }
    } catch (e: RuntimeException) {
        Log.w(TAG, "Couldn't apply changes from Clementine", e)
        null
    }

    /** What the phone keeps for [serverId], for REPORT_SYNC_STATE. */
    private suspend fun currentState(serverId: String): RequestReportSyncState {
        val free = DownloadManager.getInstance(context).createStorage()?.freeSpace() ?: -1L
        return storeMutex.withLock { syncState(store(context), serverId, free) }
    }

    /** Tells the Clementine connected what the phone keeps, if it takes REPORT_SYNC_STATE. */
    private fun reportState() {
        scope.launch {
            val syncing = RemoteRepository.syncing.value
            if (!syncing.supported || !syncing.reportsState) return@launch
            val state = currentState(syncing.serverId)
            RemoteRepository.send(
                ClementineMessage(ClementineSyncConnection.syncStateMessage(state, syncing.takesEdits))
            )
        }
    }

    private suspend fun drainPendingCleanupWhenIdle() {
        // Use tryLock() so remove() never blocks behind an active sync (which already drains
        // cleanupServers before unlocking); looping catches removals queued right before unlock.
        while (cleanupServers.isNotEmpty() && syncMutex.tryLock()) {
            try {
                drainPendingCleanupLocked()
            } finally {
                syncMutex.unlock()
            }
        }
    }

    private suspend fun drainPendingCleanupLocked() {
        val servers = cleanupServers.toList()
        if (servers.isEmpty()) return
        removeUnwantedOutsideLock(
            store = store(context),
            storeMutex = storeMutex,
            serverIds = servers,
            delete = { uri -> context.contentResolver.delete(uri, null, null) },
            onServerSnapshotted = { cleanupServers.remove(it) },
            onFinishedLocked = ::readKept,
        )
    }

    /** Syncs now, or once more after the sync that's running. */
    @JvmStatic
    @Synchronized
    fun syncNow(connection: ClementinePlayerConnection? = null) {
        if (job?.isActive == true) {
            again = true
            return
        }
        val conn = connection ?: App.ClementineConnection ?: return
        again = false
        job = scope.launch {
            var currentConn: ClementinePlayerConnection? = conn
            while (true) {
                syncMutex.withLock {
                    // Re-read syncing state and active connection each pass in case a reconnect happened.
                    val syncing = RemoteRepository.syncing.value
                    val activeConn = currentConn ?: App.ClementineConnection
                    if (syncing.available && activeConn != null) {
                        runOnce(
                            ClementineSyncConnection(
                                syncing.serverId,
                                RemoteRepository::send,
                                RemoteRepository.syncManifests,
                                activeConn::getServerAddress,
                                isConnected = {
                                    val status = RemoteRepository.connection.value
                                    status == ConnectionStatus.CONNECTED || status == ConnectionStatus.RECONNECTED
                                },
                                disconnected = RemoteRepository.connection.map {
                                    it == ConnectionStatus.DISCONNECTED || it == ConnectionStatus.RECONNECTING
                                },
                                reportsState = { RemoteRepository.syncing.value.reportsState },
                                takesEdits = { RemoteRepository.syncing.value.takesEdits },
                                isEncrypted = activeConn::isEncrypted,
                                psk = { PairedConnections.pskFor(App.getApp(), syncing.serverId) },
                            )
                        )
                    }
                    drainPendingCleanupLocked()
                }
                drainPendingCleanupWhenIdle()
                // Check again and clear job under the Syncer lock so a concurrent syncNow() cannot
                // set again = true after we decide to exit and lose its wakeup.
                synchronized(this@Syncer) {
                    if (!again) {
                        job = null
                        return@launch
                    }
                    again = false
                    currentConn = App.ClementineConnection
                }
            }
        }
    }

    /** Waits for the sync that's running, if one is. */
    suspend fun awaitIdle() {
        synchronized(this) { job }?.join()
    }

    /**
     * Syncs over [connection], a background sync's own connection, unless a sync is running
     * already, and returns whether it did. Before that, it takes the changes to the rules made in
     * Clementine that arrive there, waiting up to [waitForEditsMs] for them. Without [downloads],
     * that's all it does. Once [stopped] says so, it downloads nothing more. A sync asked for
     * meanwhile, such as by the app connecting, runs after it.
     */
    suspend fun syncInBackground(
        connection: SyncConnection,
        waitForEditsMs: Long = 0,
        downloads: Boolean = true,
        stopped: () -> Boolean,
    ): Boolean {
        val started = synchronized(this) {
            if (job?.isActive == true) return false
            again = false
            scope.launch {
                syncMutex.withLock {
                    runOnceTakingEdits(connection, waitForEditsMs, downloads, stopped)
                    drainPendingCleanupLocked()
                }
                drainPendingCleanupWhenIdle()
                synchronized(this@Syncer) {
                    job = null
                }
            }.also { job = it }
        }
        started.join()
        // If syncNow() arrived while the background sync held job, start the deferred sync now.
        if (synchronized(this) { again }) syncNow()
        return true
    }

    /**
     * Takes the changes waiting in the Clementine at [connection], then syncs with it if
     * [downloads], and again for any changes that arrive meanwhile. Holding [syncMutex].
     */
    private suspend fun runOnceTakingEdits(
        connection: SyncConnection, waitForEditsMs: Long, downloads: Boolean, stopped: () -> Boolean,
    ) {
        if (!connection.bringsEdits) {
            if (downloads) runOnce(connection, stopped)
            return
        }
        // Clementine answers this with the changes waiting, if there are any.
        connection.reportState(currentState(connection.serverId))
        var edits = connection.edits(waitForEditsMs)
        var syncs = downloads
        do {
            if (edits.isNotEmpty()) {
                applyToStore(connection.serverId, edits)?.let {
                    connection.answerEdits(it.results)
                    drainPendingCleanupLocked()
                    syncs = downloads && (syncs || it.needsSync)
                }
            }
            // A sync reports what's kept once it's done.
            val reported = syncs && runOnce(connection, stopped)
            if (!reported && edits.isNotEmpty()) connection.reportState(currentState(connection.serverId))
            syncs = false
            edits = connection.edits(timeoutMs = 0)
        } while (edits.isNotEmpty() && !stopped())
    }

    /**
     * Tells Clementine what's kept so far, for it to show while [connection]'s sync carries on.
     * Leaves it to the next time if the rules are being changed: it's sent before they are or
     * after, so an older state never follows a newer one.
     */
    @WorkerThread
    private fun reportWhileSyncing(connection: SyncConnection) {
        if (!storeMutex.tryLock()) return
        try {
            val free = DownloadManager.getInstance(context).createStorage()?.freeSpace() ?: -1L
            connection.reportState(syncState(store(context), connection.serverId, free))
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't read what's kept", e)
        } finally {
            storeMutex.unlock()
        }
    }

    /** Syncs once, and returns whether it could start, and so told Clementine what's kept now. */
    private suspend fun runOnce(connection: SyncConnection, stopped: () -> Boolean = { false }): Boolean {
        if (!DownloadNetwork.chosen(App.getPreferences()).allowsCurrentNetwork(context)) {
            _status.update { it.copy(networkNotAllowed = true) }
            return false
        }
        val storage = DownloadManager.getInstance(context).createStorage()
        if (storage == null) {
            _status.update { it.copy(unavailable = true) }
            return false
        }
        val runCancelled = Collections.newSetFromMap(ConcurrentHashMap<Pair<Long, String>, Boolean>())
        storeMutex.withLock {
            activeCancelledRules = runCancelled
        }
        _status.update { it.copy(running = true, unavailable = false, networkNotAllowed = false) }
        val engine = SyncEngine(
            store(context), storage, SyncFiles.coversDir(context),
            delete = { uri: Uri -> context.contentResolver.delete(uri, null, null) },
            supportedFormats = ThisRenderer.capabilities(context).formatsList,
            onProgress = { ruleId, done, total ->
                val now = SyncProgress(done, total)
                progress[ruleId] = now
                var title: String? = null
                // MutableStateFlow.update may retry on contention: reset title per attempt and post
                // the notification only once after the update succeeds.
                _kept.update { current ->
                    title = null
                    current.map {
                        if (it.rule.id == ruleId) {
                            title = it.rule.title
                            it.copy(downloading = now)
                        } else {
                            it
                        }
                    }
                }
                title?.let { SyncNotification.show(context, it, done, total) }
            },
            onSongsKept = { reportWhileSyncing(connection) },
            stopped = stopped,
            isRuleStopped = { id, sourceId -> runCancelled.contains(id to sourceId) },
        )
        var result: SyncResult? = null
        var failed = false
        var state: RequestReportSyncState? = null
        try {
            result = engine.sync(connection)
        } catch (e: RuntimeException) {
            // The store or storage failing: try again next time rather than stop the app.
            Log.w(TAG, "Sync failed", e)
            failed = true
        } finally {
            progress.clear()
            SyncNotification.hide(context)
            // Clear activeCancelledRules, drop any stale Gone/old results for rules removed
            // during this run, and refresh _kept atomically under storeMutex.
            withContext(NonCancellable) {
                storeMutex.withLock {
                    activeCancelledRules = null
                    val cancelledIds = runCancelled.mapTo(HashSet()) { it.first }
                    _status.update { status ->
                        when {
                            result != null -> status.copy(
                                running = false,
                                results = result.rules - cancelledIds,
                            )
                            failed -> status.copy(running = false, unavailable = true)
                            else -> status.copy(running = false)
                        }
                    }
                    readKept()
                    state = try {
                        syncState(store(context), connection.serverId, storage.freeSpace())
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Couldn't read what's kept", e)
                        null
                    }
                }
            }
            // What the sync changed, for Clementine to show.
            state?.let(connection::reportState)
        }
        return true
    }

    private const val TAG = "Syncer"
}
