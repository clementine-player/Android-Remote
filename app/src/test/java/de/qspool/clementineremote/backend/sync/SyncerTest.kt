package de.qspool.clementineremote.backend.sync

import androidx.core.content.edit
import de.qspool.clementineremote.App
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestReportSyncState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestSyncManifest
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseSyncManifest
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SongMetadata
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncDelivery
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEdit
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEditKind
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEditResult
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncItem
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncManifestState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncRuleState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncSourceKind
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Regression tests for [Syncer] rule removal and re-keeping across SQLite rowid reuse. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SyncerTest {

    private lateinit var store: SyncStore

    @Before
    fun setUp() {
        App.ClementineConnection = null
        App.getPreferences().edit(commit = true) {
            putString(SharedPreferencesKeys.SP_SYNC_SERVER_ID, SERVER)
            remove(SharedPreferencesKeys.SP_DOWNLOAD_DIR)
            remove(SharedPreferencesKeys.SP_DOWNLOAD_NETWORK)
            putBoolean(SharedPreferencesKeys.SP_WIFI_ONLY, false)
        }
        store = Syncer.store(App.getApp())
        clearRules()
    }

    @After
    fun tearDown() {
        clearRules()
        App.ClementineConnection = null
        App.getPreferences().edit(commit = true) {
            remove(SharedPreferencesKeys.SP_SYNC_SERVER_ID)
        }
    }

    private fun clearRules() {
        for (rule in store.rules(SERVER)) {
            store.removeRule(rule.id)
        }
        for (item in store.items(SERVER)) {
            store.removeItem(SERVER, item.itemKey)
        }
    }

    private fun rule(sourceId: String) = SyncRule(
        serverId = SERVER,
        sourceId = sourceId,
        title = "Mix",
        kind = SyncSourceKind.SYNC_SOURCE_KIND_PLAYLIST,
        refreshPolicy = RefreshPolicy.ON_CONNECT,
    )

    private fun item(key: String): SyncItem = SyncItem.newBuilder()
        .setItemKey(key)
        .setVersion("1")
        .setDelivery(SyncDelivery.SYNC_DELIVERY_ORIGINAL)
        .setMimeType("audio/flac")
        .setSizeBytes(4)
        .setUrl("/d/$key")
        .setSong(SongMetadata.newBuilder().setTitle(key).setArtist("Artist").setAlbum("Album"))
        .build()

    private fun awaitCondition(description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (!condition()) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("Timed out waiting for: $description")
            }
            Thread.sleep(10)
        }
    }

    @Test
    fun removedRuleWhileIdleSyncsWhenReKeptWithReusedRowId() {
        Syncer.keep(listOf(rule("playlist/mix")))
        awaitCondition("initial rule stored") { store.rules(SERVER).size == 1 }
        val originalId = store.rules(SERVER).single().id

        Syncer.remove(originalId)
        awaitCondition("rule removed") { store.rules(SERVER).isEmpty() }

        Syncer.keep(listOf(rule("playlist/mix")))
        awaitCondition("re-kept rule stored") { store.rules(SERVER).size == 1 }
        val reKeptId = store.rules(SERVER).single().id
        assertEquals(originalId, reKeptId)

        val connection = object : SyncConnection {
            override val serverId = SERVER
            val requests = ArrayList<String>()

            override fun manifest(request: RequestSyncManifest): ResponseSyncManifest {
                requests += request.sourceId
                return ResponseSyncManifest.newBuilder()
                    .setSourceId(request.sourceId)
                    .setState(SyncManifestState.SYNC_MANIFEST_STATE_READY)
                    .addItems(item("song-a"))
                    .build()
            }

            override fun open(path: String): InputStream = ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
        }

        val ran = runBlocking { Syncer.syncInBackground(connection) { false } }
        assertTrue(ran)
        assertEquals(listOf("playlist/mix"), connection.requests)
        assertEquals(RuleResult.Synced(1, 1, 0), Syncer.status.value.results[reKeptId])
        assertEquals(listOf("song-a"), store.ruleItems(reKeptId).map { it.itemKey })
    }

    @Test
    fun removedAndReKeptRuleDuringSyncDoesNotLeakGoneOrStayCancelled() {
        Syncer.keep(listOf(rule("playlist/mix")))
        awaitCondition("initial rule stored") { store.rules(SERVER).size == 1 }
        val originalId = store.rules(SERVER).single().id

        val started = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val firstPassConnection = object : SyncConnection {
            override val serverId = SERVER

            override fun manifest(request: RequestSyncManifest): ResponseSyncManifest =
                ResponseSyncManifest.newBuilder()
                    .setSourceId(request.sourceId)
                    .setState(SyncManifestState.SYNC_MANIFEST_STATE_READY)
                    .addItems(item("song-a"))
                    .build()

            override fun open(path: String): InputStream {
                started.countDown()
                assertTrue(allowFinish.await(5, TimeUnit.SECONDS))
                return ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
            }
        }

        val syncThread = Thread {
            runBlocking { Syncer.syncInBackground(firstPassConnection) { false } }
        }.apply { start() }

        assertTrue(started.await(5, TimeUnit.SECONDS))

        Syncer.remove(originalId)
        awaitCondition("rule removed mid-sync") { store.rule(originalId) == null }

        Syncer.keep(listOf(rule("playlist/mix")))
        awaitCondition("re-kept rule stored mid-sync") { store.rules(SERVER).size == 1 }
        val reKeptId = store.rules(SERVER).single().id
        assertEquals(originalId, reKeptId)

        allowFinish.countDown()
        syncThread.join(5_000L)
        assertTrue(!syncThread.isAlive)

        // Stale Gone from the aborted old run must not land under the reused rowid.
        assertNull(Syncer.status.value.results[reKeptId])
        assertNull(Syncer.kept.value.single { it.rule.id == reKeptId }.result)
        assertTrue(store.ruleItems(reKeptId).isEmpty())

        // Subsequent sync must process the re-kept rule normally.
        val secondPassConnection = object : SyncConnection {
            override val serverId = SERVER
            override fun manifest(request: RequestSyncManifest): ResponseSyncManifest =
                ResponseSyncManifest.newBuilder()
                    .setSourceId(request.sourceId)
                    .setState(SyncManifestState.SYNC_MANIFEST_STATE_READY)
                    .addItems(item("song-a"))
                    .build()

            override fun open(path: String): InputStream = ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
        }

        val ranSecond = runBlocking { Syncer.syncInBackground(secondPassConnection) { false } }
        assertTrue(ranSecond)
        assertEquals(RuleResult.Synced(1, 1, 0), Syncer.status.value.results[reKeptId])
        assertEquals(listOf("song-a"), store.ruleItems(reKeptId).map { it.itemKey })
    }

    /** A background connection that brings each of [arriving] in turn, and writes down what it's told. */
    private inner class EditingConnection(vararg arriving: List<SyncEdit>) : SyncConnection {
        override val serverId = SERVER
        override val bringsEdits = true
        private val arriving = ArrayDeque(arriving.toList())
        val log = ArrayList<String>()

        override fun reportState(state: RequestReportSyncState) {
            log += "keeps ${state.rulesList.map { it.sourceId }}"
        }

        override suspend fun edits(timeoutMs: Long): List<SyncEdit> = arriving.removeFirstOrNull().orEmpty()

        override fun answerEdits(results: List<SyncEditResult>) {
            log += "answers ${results.map { it.editId to it.outcome.name.removePrefix("SYNC_EDIT_OUTCOME_") }}"
        }

        override fun manifest(request: RequestSyncManifest): ResponseSyncManifest {
            log += "syncs ${request.sourceId}"
            return ResponseSyncManifest.newBuilder()
                .setSourceId(request.sourceId)
                .setState(SyncManifestState.SYNC_MANIFEST_STATE_READY)
                .addItems(item("song-${request.sourceId}"))
                .build()
        }

        override fun open(path: String): InputStream = ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
    }

    private fun adding(editId: String, sourceId: String): SyncEdit = SyncEdit.newBuilder()
        .setEditId(editId)
        .setKind(SyncEditKind.SYNC_EDIT_KIND_ADD_RULE)
        .setRule(
            SyncRuleState.newBuilder().setSourceId(sourceId).setTitle("Mix")
                .setKind(SyncSourceKind.SYNC_SOURCE_KIND_PLAYLIST)
        )
        .build()

    @Test
    fun aBackgroundSyncTakesTheChangesFirstAndThoseThatArriveMeanwhile() {
        val connection = EditingConnection(
            listOf(adding("test-edit-1", "playlist/one")), listOf(adding("test-edit-2", "playlist/two")))
        assertTrue(runBlocking { Syncer.syncInBackground(connection) { false } })
        assertEquals(
            listOf(
                "keeps []",
                "answers [(test-edit-1, APPLIED)]", "syncs playlist/one", "keeps [playlist/one]",
                "answers [(test-edit-2, APPLIED)]", "syncs playlist/one", "syncs playlist/two",
                "keeps [playlist/one, playlist/two]",
            ),
            connection.log,
        )
    }

    @Test
    fun changesAreTakenWithoutDownloadingWhereDownloadOverSaysNo() {
        val connection = EditingConnection(listOf(adding("test-edit-3", "playlist/one")))
        assertTrue(runBlocking { Syncer.syncInBackground(connection, downloads = false) { false } })
        assertEquals(
            listOf("keeps []", "answers [(test-edit-3, APPLIED)]", "keeps [playlist/one]"), connection.log)
    }

    private companion object {
        const val SERVER = "4f1c2d6e-8a0b-4c8e-9b7a-2e3f5d6c7b8a"
    }
}
