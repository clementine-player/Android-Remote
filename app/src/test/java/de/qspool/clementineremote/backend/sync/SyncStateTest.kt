package de.qspool.clementineremote.backend.sync

import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SongMetadata
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncDelivery
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncItemHold
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncRefresh
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncSourceKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** What REPORT_SYNC_STATE tells Clementine the phone keeps. */
@RunWith(RobolectricTestRunner::class)
class SyncStateTest {

    private lateinit var store: SyncStore

    @Before
    fun setUp() {
        store = SyncStore(RuntimeEnvironment.getApplication(), name = null)
    }

    @After
    fun tearDown() {
        store.close()
    }

    private fun item(itemKey: String, sizeBytes: Long, serverId: String = SERVER, pinned: Boolean = false) =
        SyncedItem(
            serverId = serverId,
            itemKey = itemKey,
            version = "v$itemKey",
            uri = "content://media/external/audio/media/1",
            mimeType = "audio/ogg",
            sizeBytes = sizeBytes,
            delivery = SyncDelivery.SYNC_DELIVERY_ORIGINAL,
            artKey = null,
            metadata = SongMetadata.newBuilder().setTitle("Title of $itemKey").build().toByteArray(),
            pinned = pinned,
            addedAt = 1_700_000_000_000,
        )

    @Test
    fun reportsRulesInOrderWithTheirSongs() {
        val running = store.addRule(
            SyncRule(
                serverId = SERVER, sourceId = "playlist/7", title = "Running",
                kind = SyncSourceKind.SYNC_SOURCE_KIND_PLAYLIST, refreshPolicy = RefreshPolicy.ON_CONNECT,
                limitItems = 50, position = 1, lastSyncedAt = 1_700_000_000_000,
            )
        )
        val album = store.addRule(
            SyncRule(
                serverId = SERVER, sourceId = "library/album/Radiohead/OK Computer", title = "OK Computer",
                kind = SyncSourceKind.SYNC_SOURCE_KIND_ALBUM, refreshPolicy = RefreshPolicy.NEVER, position = 0,
            )
        )
        store.addRule(
            SyncRule(
                serverId = OTHER_SERVER, sourceId = "playlist/1", title = "Elsewhere",
                kind = SyncSourceKind.SYNC_SOURCE_KIND_PLAYLIST, refreshPolicy = RefreshPolicy.NEVER,
            )
        )
        store.putItem(item("library/1", 100))
        store.putItem(item("library/2", 200))
        store.putItem(item("library/9", 900, serverId = OTHER_SERVER))
        store.setRuleItems(album, SERVER, listOf("library/2", "library/1"))
        store.setRuleItems(running, SERVER, listOf("library/1"))

        val state = syncState(store, SERVER, freeBytes = 5000)

        assertEquals(listOf("OK Computer", "Running"), state.rulesList.map { it.title })
        val first = state.getRules(0)
        assertEquals(store.rule(album)!!.ruleId, first.ruleId)
        assertEquals(1L, first.revision)
        assertEquals(SyncSourceKind.SYNC_SOURCE_KIND_ALBUM, first.kind)
        assertEquals(SyncRefresh.SYNC_REFRESH_NEVER, first.refresh)
        assertEquals(listOf("library/2", "library/1"), first.itemKeysList)
        assertFalse(first.hasLastSyncedMsec())
        val second = state.getRules(1)
        assertEquals(SyncRefresh.SYNC_REFRESH_ON_CONNECT, second.refresh)
        assertEquals(50, second.limitItems)
        assertEquals(1_700_000_000_000, second.lastSyncedMsec)

        assertEquals(setOf("library/1", "library/2"), state.itemsList.map { it.itemKey }.toSet())
        assertEquals(300L, state.storage.usedBytes)
        assertEquals(5000L, state.storage.freeBytes)
    }

    @Test
    fun songsOutsideTheLibrarySayWhatTheyAre() {
        store.putItem(item("library/1", 100))
        store.putItem(item("url/https://example.com/a.mp3", 100, pinned = true))

        val items = syncState(store, SERVER, freeBytes = -1).itemsList.associateBy { it.itemKey }

        assertFalse(items.getValue("library/1").hasSong())
        assertEquals(SyncItemHold.SYNC_ITEM_HOLD_RULES, items.getValue("library/1").hold)
        val url = items.getValue("url/https://example.com/a.mp3")
        assertEquals("Title of url/https://example.com/a.mp3", url.song.title)
        assertEquals(SyncItemHold.SYNC_ITEM_HOLD_PINNED, url.hold)
    }

    @Test
    fun unknownFreeSpaceIsLeftOut() {
        val state = syncState(store, SERVER, freeBytes = -1)
        assertTrue(state.hasStorage())
        assertFalse(state.storage.hasFreeBytes())
    }

    private companion object {
        const val SERVER = "4f1c2d6e-8a0b-4c8e-9b7a-2e3f5d6c7b8a"
        const val OTHER_SERVER = "9d8c7b6a-5f4e-4d3c-8b2a-1f0e9d8c7b6a"
    }
}
