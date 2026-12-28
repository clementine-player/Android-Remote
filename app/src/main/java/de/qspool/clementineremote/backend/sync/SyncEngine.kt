package de.qspool.clementineremote.backend.sync

import android.annotation.SuppressLint
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.WorkerThread
import de.qspool.clementineremote.backend.downloader.DownloadStorage
import de.qspool.clementineremote.backend.downloader.FileDownloadStorage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestReportSyncState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.AudioFormat
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestSyncManifest
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseSyncManifest
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEdit
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEditResult
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncItem
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncManifestState
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** An opened HTTP response stream for a synced song, with optional partial/ETag state. */
data class OpenedSyncStream(
    val stream: InputStream,
    val partial: Boolean = false,
    val etag: String? = null,
)

/** How the engine talks to the Clementine it syncs with, while connected to it. */
@WorkerThread
interface SyncConnection {
    /** The Clementine's server_id. */
    val serverId: String

    /** Asks Clementine for a rule's manifest, and waits for it. */
    @Throws(IOException::class)
    fun manifest(request: RequestSyncManifest): ResponseSyncManifest

    /** Opens a path Clementine gave, such as a song's /d/ or cover's /a/ URL, on its HTTP server. */
    @Throws(IOException::class)
    fun open(path: String): InputStream

    /** Opens [path], asking to resume from [offset] when [ifRange] still matches Clementine's ETag. */
    @Throws(IOException::class)
    fun open(path: String, offset: Long, ifRange: String?): OpenedSyncStream =
        OpenedSyncStream(open(path), partial = false, etag = null)

    /** Tells Clementine what the phone keeps, if it takes REPORT_SYNC_STATE. Doesn't wait. */
    fun reportState(state: RequestReportSyncState) {}

    /**
     * Whether the changes made in Clementine to the phone's rules arrive here ([edits]). It sends
     * them once it's told what the phone keeps. Not on the app's own connection, where [Syncer]
     * hears them itself.
     */
    val bringsEdits: Boolean get() = false

    /** The next changes to arrive, waiting up to [timeoutMs] for some; empty if none have. */
    suspend fun edits(timeoutMs: Long): List<SyncEdit> = emptyList()

    /** Tells Clementine what became of the changes, with one of [results] for each. */
    fun answerEdits(results: List<SyncEditResult>) {}
}

/** What a sync did for each rule, by rule id. */
data class SyncResult(
    val rules: Map<Long, RuleResult>,
    /** Songs deleted because no rule wants them any more. */
    val removed: Int,
)

sealed interface RuleResult {
    /** [downloaded] new or changed songs; [skipped] are the songs Clementine left out. */
    data class Synced(val songs: Int, val downloaded: Int, val skipped: Int) : RuleResult

    /** Clementine needs setting up first; [message] says how, in the user's language. */
    data class NeedsSetup(val message: String) : RuleResult

    /** The rule's source no longer exists on Clementine. Its songs are kept. */
    data object Gone : RuleResult

    /** The rule couldn't sync, for now: it's tried again next time. */
    data class Failed(val error: IOException) : RuleResult
}

/**
 * Brings what's on the phone in line with the rules for one Clementine: asks for each rule's
 * manifest, downloads the songs that are new or changed into [storage] (Music/Clementine/Synced/)
 * with their covers into [covers], and deletes the songs that no rule wants any more. A song in
 * several rules is downloaded once, and a cover many songs share is too. Conversions come later.
 *
 * [supportedFormats] are what the phone plays, as for streaming, and [delete] removes a song
 * [storage] saved, by its URI. [onProgress] hears how many of a rule's songs to download have
 * been, before the first and after each one. [onSongsKept] is called every [SONGS_KEPT_INTERVAL_MS]
 * or so while songs are downloading, after one is, with those so far in the store and in their
 * rule. [elapsed] is the time that's measured by. Once [stopped] says so, as when Android ends a
 * background sync, it downloads nothing more: the rule being synced fails, the rules after it
 * aren't tried, and every song downloaded so far stays.
 */
@WorkerThread
class SyncEngine(
    private val store: SyncStore,
    private val storage: DownloadStorage,
    private val covers: File,
    private val delete: (Uri) -> Unit,
    private val supportedFormats: List<AudioFormat>,
    private val now: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val onProgress: (ruleId: Long, done: Int, total: Int) -> Unit = { _, _, _ -> },
    private val onSongsKept: () -> Unit = {},
    private val stopped: () -> Boolean = { false },
    private val isRuleStopped: (Long, String) -> Boolean = { _, _ -> false },
) {

    // Track the active (id, sourceId) across threads so copy() aborts mid-transfer if
    // Syncer.remove() deletes that rule, without matching a reused SQLite rowid.
    @Volatile
    private var activeRuleId: Long = -1L

    @Volatile
    private var activeRuleSourceId: String = ""

    // When onSongsKept was last called, or the sync started.
    private var songsKeptAt = 0L

    fun sync(connection: SyncConnection): SyncResult {
        // Drop expired or 0-byte staging files while preserving recent resumable .part files.
        sweepOrphanPartials()
        songsKeptAt = elapsed()
        val result = syncRules(connection)
        // Once a sync finishes cleanly without interruptions or failed rules, no item in any active
        // manifest should still have an incomplete .part file; anything left is stale.
        if (!stopped() && result.rules.values.none { it is RuleResult.Failed }) {
            sweepAllPartials()
        }
        return result
    }

    private fun syncRules(connection: SyncConnection): SyncResult {
        val serverId = connection.serverId
        val results = LinkedHashMap<Long, RuleResult>()
        for (rule in store.rules(serverId)) {
            if (stopped()) break
            if (isRuleStopped(rule.id, rule.sourceId)) continue
            // A rule kept as it is has its songs once it has synced. The other policies refresh
            // on every sync for now; intervals and listening come later.
            if (rule.refreshPolicy == RefreshPolicy.NEVER && rule.lastSyncedAt > 0) continue
            results[rule.id] = try {
                activeRuleId = rule.id
                activeRuleSourceId = rule.sourceId
                syncRule(connection, rule)
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't sync \"${rule.title}\"", e)
                RuleResult.Failed(e)
            }
        }

        // Only once every rule has had its say: a song moving from one rule to another stays.
        return SyncResult(results, removeUnwanted(store, serverId, delete))
    }

    private fun syncRule(connection: SyncConnection, rule: SyncRule): RuleResult {
        val manifest = connection.manifest(request(rule))
        when (manifest.state) {
            SyncManifestState.SYNC_MANIFEST_STATE_UNSPECIFIED,
            SyncManifestState.SYNC_MANIFEST_STATE_READY -> {}
            SyncManifestState.SYNC_MANIFEST_STATE_NEEDS_SETUP ->
                return RuleResult.NeedsSetup(manifest.message)
            SyncManifestState.SYNC_MANIFEST_STATE_GONE -> return RuleResult.Gone
            // Never treat unknown/error states as READY, or an empty itemsList would wipe rule_items.
            else ->
                throw IOException("Unsupported manifest state ${manifest.state}")
        }

        // A playlist can have a song more than once; the phone keeps it once, where it first comes.
        val wanted = manifest.itemsList.distinctBy { it.itemKey }.map { item ->
            val have = store.item(rule.serverId, item.itemKey)
            Triple(item, have, have == null || have.version != item.version)
        }
        val total = wanted.count { it.third }
        Log.i(TAG, "\"${rule.title}\": ${wanted.size} songs, $total to download")
        if (total > 0) onProgress(rule.id, 0, total)
        var downloaded = 0
        val keys = ArrayList<String>()
        try {
            for ((item, have, changed) in wanted) {
                if (stopped() || isRuleStopped(rule.id, rule.sourceId)) throw IOException("The sync was stopped")
                if (changed) {
                    download(connection, rule.serverId, item, have)
                    downloaded++
                    onProgress(rule.id, downloaded, total)
                } else if (have != null && have.artKey != item.artKey()) {
                    // The same song with another cover, or one kept before covers were.
                    store.putItem(have.copy(artKey = art(connection, item)))
                }
                keys += item.itemKey
                if (changed && elapsed() - songsKeptAt >= SONGS_KEPT_INTERVAL_MS) {
                    // If the rule was removed meanwhile, the next song's check stops it.
                    if (store.mergeRuleItemsIfSource(rule.id, rule.sourceId, rule.serverId, keys)) {
                        onSongsKept()
                    }
                    songsKeptAt = elapsed()
                }
            }
        } catch (e: IOException) {
            if (isRuleStopped(rule.id, rule.sourceId)) {
                return RuleResult.Gone
            }
            // Keep the songs downloaded so far as well as those it had, so a sync cut short
            // carries on next time rather than starting again. Source-checked writes prevent a
            // concurrently removed rule from modifying a new rule that reused its SQLite rowid.
            if (!store.mergeRuleItemsIfSource(rule.id, rule.sourceId, rule.serverId, keys)) {
                return RuleResult.Gone
            }
            throw e
        } finally {
            activeRuleId = -1L
            activeRuleSourceId = ""
        }
        // Reject finalizing rule_items if the rule was removed (or replaced at the same rowid)
        // during the download loop.
        if (isRuleStopped(rule.id, rule.sourceId) ||
            !store.setRuleItemsIfSource(rule.id, rule.sourceId, rule.serverId, keys, now())
        ) {
            return RuleResult.Gone
        }
        return RuleResult.Synced(keys.size, downloaded, manifest.skipped)
    }

    private fun request(rule: SyncRule): RequestSyncManifest {
        val builder = RequestSyncManifest.newBuilder()
            .setSourceId(rule.sourceId)
            .addAllSupportedFormats(supportedFormats)
            .setSeed(rule.seed)
        if (rule.limitItems > 0) builder.limitItems = rule.limitItems
        if (rule.limitBytes > 0) builder.limitBytes = rule.limitBytes
        return builder.build()
    }

    /** Downloads [item], replacing the older version [have] if there is one. */
    private fun download(connection: SyncConnection, serverId: String, item: SyncItem, have: SyncedItem?) {
        // Snapshot both volatile fields together so a concurrent finally clear can't tear them.
        val transferStopped = {
            val id = activeRuleId
            val sourceId = activeRuleSourceId
            stopped() || (id >= 0L && isRuleStopped(id, sourceId))
        }
        if (transferStopped()) throw IOException("The sync was stopped")

        // Fail before opening HTTP streams or staging space when destination already lacks room.
        val destFree = storage.freeSpace()
        if (destFree >= 0L && item.sizeBytes > 0L && destFree < item.sizeBytes) {
            throw IOException("Insufficient free space for ${item.itemKey}")
        }

        val song = item.song
        val dir = SyncFiles.relativeDir(song)
        val name = SyncFiles.freeName(storage, dir, SyncFiles.fileName(song, item.mimeType), have?.uri)

        val timing = DownloadTiming(item.itemKey, item.sizeBytes)
        val fileStorage = storage as? FileDownloadStorage
        val partialDir = fileStorage?.partialDir() ?: File(covers, ".partial")
        val partialKey = partialCacheKey(serverId, item.itemKey)
        val partialFile = File(partialDir, "$partialKey.part")
        val metaFile = File(partialDir, "$partialKey.meta")
        val itemVersion = item.version.toString()
        val (resumeOffset, resumeEtag) = readPartialMeta(partialFile, metaFile, itemVersion)

        val extraStaging = if (item.sizeBytes > 0L) (item.sizeBytes - resumeOffset).coerceAtLeast(0L) else 0L
        val stagingFree = availableBytes(partialDir)
        // Stage on destination volume for FileDownloadStorage (zero-copy rename), or in internal cache
        // only when staging won't risk filling internal storage or requiring 2x free space on destination.
        val stageLocally = fileStorage != null ||
            item.sizeBytes <= 0L ||
            ((stagingFree < 0L || stagingFree >= extraStaging * 2L) &&
                (destFree < 0L || destFree >= item.sizeBytes + extraStaging))

        val uri: Uri = if (stageLocally) {
            val opened = connection.open(item.url, resumeOffset, resumeEtag)
            timing.phase("opened")
            val activeEtag = opened.etag ?: resumeEtag ?: "${item.itemKey}:${item.version}"
            try {
                partialDir.mkdirs()
                writePartialMeta(metaFile, itemVersion, activeEtag)
                opened.stream.use { input ->
                    // Append only when the server returned 206 at our offset; 200/416 retries start at 0.
                    FileOutputStream(partialFile, opened.partial && resumeOffset > 0).use { out ->
                        copy(input, out, timing, transferStopped)
                    }
                }
                timing.phase("copied")
            } catch (e: IOException) {
                timing.failed(e)
                throw e
            }

            if (fileStorage != null) {
                try {
                    fileStorage.commitPartial(dir, name, partialFile).also {
                        timing.phase("committed")
                    }
                } catch (e: IOException) {
                    timing.failed(e)
                    throw e
                }
            } else {
                val pending = storage.create(dir, name)
                timing.phase("created")
                try {
                    FileInputStream(partialFile).use { input ->
                        input.copyTo(pending.outputStream)
                    }
                    pending.commit().also { timing.phase("committed") }
                } catch (e: IOException) {
                    timing.failed(e)
                    pending.abort()
                    throw e
                } catch (e: RuntimeException) {
                    // MediaStore reports some failures, such as a full volume, as runtime exceptions.
                    timing.failed(e)
                    pending.abort()
                    throw IOException(e)
                } finally {
                    // Network copy failures already threw above (leaving .part/.meta to resume);
                    // once staging finishes and MediaStore copy begins, discard .part either way.
                    partialFile.delete()
                }
            }.also {
                partialFile.delete()
                metaFile.delete()
            }
        } else {
            partialFile.delete()
            metaFile.delete()
            // Tight storage: stream straight to PendingSong, opening HTTP before creating the
            // pending entry so a failed open doesn't leave an orphan MediaStore row.
            val opened = connection.open(item.url, 0L, null)
            timing.phase("opened")
            val pending = try {
                storage.create(dir, name)
            } catch (e: IOException) {
                opened.stream.close()
                throw e
            } catch (e: RuntimeException) {
                opened.stream.close()
                throw IOException(e)
            }
            timing.phase("created")
            try {
                opened.stream.use { input ->
                    copy(input, pending.outputStream, timing, transferStopped)
                }
                timing.phase("copied")
                pending.commit().also { timing.phase("committed") }
            } catch (e: IOException) {
                timing.failed(e)
                pending.abort()
                throw e
            } catch (e: RuntimeException) {
                timing.failed(e)
                pending.abort()
                throw IOException(e)
            }
        }
        timing.done()

        if (have != null && have.uri != uri.toString()) {
            try {
                delete(Uri.parse(have.uri))
            } catch (ignored: RuntimeException) {
            }
        }
        store.putItem(
            SyncedItem(
                serverId = serverId,
                itemKey = item.itemKey,
                version = item.version,
                uri = uri.toString(),
                mimeType = item.mimeType,
                sizeBytes = item.sizeBytes,
                delivery = item.delivery,
                artKey = art(connection, item),
                metadata = song.toByteArray(),
                pinned = have?.pinned ?: false,
                addedAt = have?.addedAt ?: now(),
            )
        )
    }

    private fun partialCacheKey(serverId: String, itemKey: String): String {
        // NUL separator prevents collisions when serverId or itemKey contains delimiters.
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$serverId\u0000$itemKey".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun readPartialMeta(partial: File, meta: File, expectedVersion: String): Pair<Long, String?> {
        if (!partial.isFile || partial.length() <= 0L || !meta.isFile) {
            return 0L to null
        }
        val lines = try {
            meta.readLines()
        } catch (e: IOException) {
            return 0L to null
        }
        val version = lines.getOrNull(0)
        val etag = lines.getOrNull(1)?.takeIf { it.isNotBlank() }
        // Discard mismatched or incomplete pairs so stale bytes from another version aren't resumed.
        if (version != expectedVersion || etag == null) {
            partial.delete()
            meta.delete()
            return 0L to null
        }
        return partial.length() to etag
    }

    private fun writePartialMeta(meta: File, version: String, etag: String?) {
        try {
            meta.writeText(version + "\n" + etag.orEmpty())
        } catch (ignored: IOException) {
        }
    }

    @SuppressLint("UsableSpace")
    private fun availableBytes(dir: File): Long {
        // File.usableSpace returns 0 for non-existent dirs; walk up to the first existing ancestor.
        var existing: File? = dir
        while (existing != null && !existing.exists()) {
            existing = existing.parentFile
        }
        return existing?.usableSpace ?: -1L
    }

    private fun partialDirs(): List<File> = buildList {
        add(File(covers, ".partial"))
        (storage as? FileDownloadStorage)?.partialDir()?.let { add(it) }
    }

    private fun sweepOrphanPartials() {
        val staleCutoff = now() - STALE_PARTIAL_AGE_MS
        for (dir in partialDirs()) {
            val files = dir.listFiles() ?: continue
            for (file in files) {
                val name = file.name
                // Delete 0-byte or >7-day .part files and orphaned .meta files whose .part is gone.
                if (name.endsWith(".part") &&
                    (file.length() == 0L || file.lastModified() in 1L until staleCutoff)
                ) {
                    val key = name.removeSuffix(".part")
                    file.delete()
                    File(dir, "$key.meta").delete()
                } else if (name.endsWith(".meta")) {
                    val key = name.removeSuffix(".meta")
                    val part = File(dir, "$key.part")
                    if (!part.isFile || part.length() == 0L) {
                        file.delete()
                    }
                }
            }
        }
    }

    private fun sweepAllPartials() {
        for (dir in partialDirs()) {
            dir.listFiles()?.forEach { it.delete() }
        }
    }

    /**
     * The key of [item]'s cover, downloading it if the phone doesn't have it yet; null if it has
     * none, or it couldn't be downloaded, so it's tried again next time. A song without a cover of
     * its own from Clementine shows the one in its file, if any.
     */
    private fun art(connection: SyncConnection, item: SyncItem): String? {
        val key = item.artKey() ?: return null
        val file = SyncFiles.artFile(covers, key) ?: return null
        if (store.art(key) != null) return key

        // Downloaded beside it first, so a download cut short leaves no half a cover.
        val partial = File(covers, ".${UUID.randomUUID()}.part")
        return try {
            covers.mkdirs()
            connection.open(item.art.url).use { input ->
                partial.outputStream().use { input.copyTo(it) }
            }
            if (!partial.renameTo(file)) throw IOException("Couldn't save the cover $key")
            store.putArt(SyncedArt(key, Uri.fromFile(file).toString(), file.length()))
            key
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't download the cover of ${item.itemKey}", e)
            partial.delete()
            null
        }
    }
}

/** The key of the cover Clementine sent with the song, or null if it sent none. */
private fun SyncItem.artKey(): String? = if (hasArt() && art.key.isNotEmpty()) art.key else null

/** Copies [input] to [output], timing the reads (the network) and the writes (storage). */
private fun copy(input: InputStream, output: OutputStream, timing: DownloadTiming, stopped: () -> Boolean) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        if (stopped()) throw IOException("The sync was stopped")
        val read = timing.reading { input.read(buffer) }
        if (read < 0) return
        // Re-check after blocking read() so cancellation aborts before writing more bytes.
        if (stopped()) throw IOException("The sync was stopped")
        timing.writing { output.write(buffer, 0, read) }
        timing.copied(read)
    }
}

/**
 * Logs how long a song's download spends in each step, so a stall shows where it is: making the
 * file in MediaStore, opening the download, reading it, writing it, or committing the file. A
 * single read or write that blocks for long is logged as it ends.
 */
private class DownloadTiming(private val itemKey: String, private val expectedBytes: Long) {
    private val start = SystemClock.elapsedRealtime()
    private var phaseStart = start
    private val phases = StringBuilder()
    private var bytes = 0L
    private var readMs = 0L
    private var writeMs = 0L

    fun phase(name: String) {
        val now = SystemClock.elapsedRealtime()
        phases.append(' ').append(name).append('=').append(now - phaseStart).append("ms")
        phaseStart = now
    }

    fun <T> reading(read: () -> T): T = timed("read") { read() }.also { readMs += it.second }.first

    fun writing(write: () -> Unit) {
        writeMs += timed("write") { write() }.second
    }

    fun copied(count: Int) {
        bytes += count
    }

    private fun <T> timed(what: String, block: () -> T): Pair<T, Long> {
        val before = SystemClock.elapsedRealtime()
        val result = block()
        val took = SystemClock.elapsedRealtime() - before
        if (took >= SLOW_MS) {
            Log.w(TAG, "$itemKey: a $what took ${took}ms, at $bytes of $expectedBytes bytes")
        }
        return result to took
    }

    fun done() {
        Log.d(TAG, "$itemKey: $bytes bytes in ${SystemClock.elapsedRealtime() - start}ms (reading ${readMs}ms, writing ${writeMs}ms)$phases")
    }

    fun failed(e: Exception) {
        Log.w(TAG, "$itemKey: failed after ${SystemClock.elapsedRealtime() - start}ms at $bytes of $expectedBytes bytes " +
            "(reading ${readMs}ms, writing ${writeMs}ms)$phases: $e")
    }

    private companion object {
        const val SLOW_MS = 2_000L
    }
}

private const val TAG = "SyncEngine"
private const val STALE_PARTIAL_AGE_MS = 7L * 24 * 60 * 60 * 1000L
private const val SONGS_KEPT_INTERVAL_MS = 5_000L

/** Deletes [serverId]'s songs that no rule wants, as after a rule is removed. Returns how many. */
@WorkerThread
fun removeUnwanted(store: SyncStore, serverId: String, delete: (Uri) -> Unit): Int {
    val items = store.unwantedItems(serverId)
    deleteItemUris(items, delete)
    var removed = 0
    for (item in items) {
        removed += store.removeItemIfUnwanted(serverId, item.itemKey)
    }
    deleteArtPaths(pruneUnusedArt(store))
    return removed
}

/**
 * Deletes unwanted synced songs and newly unused covers for [serverIds] without holding [storeMutex]
 * across file/MediaStore I/O.
 *
 * Callers must hold `Syncer.syncMutex` so no sync adds rule references concurrently; the
 * snapshot-to-delete window relies on keeping rules/items un-pinned while outside a sync
 * (`removeItemIfUnwanted` re-checks rule references and `pinned` before deleting rows).
 */
suspend fun removeUnwantedOutsideLock(
    store: SyncStore,
    storeMutex: Mutex,
    serverIds: Collection<String>,
    delete: (Uri) -> Unit,
    onServerSnapshotted: (String) -> Unit = {},
    onFinishedLocked: () -> Unit = {},
): Int {
    if (serverIds.isEmpty()) return 0
    val itemsToDelete = storeMutex.withLock {
        serverIds.map { serverId ->
            onServerSnapshotted(serverId)
            serverId to store.unwantedItems(serverId)
        }
    }
    for ((_, items) in itemsToDelete) {
        deleteItemUris(items, delete)
    }
    var removed = 0
    val artPaths = storeMutex.withLock {
        for ((serverId, items) in itemsToDelete) {
            for (item in items) {
                removed += store.removeItemIfUnwanted(serverId, item.itemKey)
            }
        }
        val unusedPaths = pruneUnusedArt(store)
        onFinishedLocked()
        unusedPaths
    }
    deleteArtPaths(artPaths)
    return removed
}

private fun deleteItemUris(items: List<SyncedItem>, delete: (Uri) -> Unit) {
    for (item in items) {
        try {
            delete(Uri.parse(item.uri))
        } catch (_: RuntimeException) {
            // Already gone, say if the user deleted it: forget it all the same.
        }
    }
}

private fun pruneUnusedArt(store: SyncStore): List<String> {
    val unused = store.unusedArt()
    for (art in unused) {
        store.removeArt(art.artKey)
    }
    return unused.mapNotNull { Uri.parse(it.uri).path }
}

private fun deleteArtPaths(paths: List<String>) {
    for (path in paths) {
        File(path).delete()
    }
}
