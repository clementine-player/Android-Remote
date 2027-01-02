package de.qspool.clementineremote.ui.connect

import de.qspool.clementineremote.R
import de.qspool.clementineremote.backend.pairing.Pairing
import de.qspool.clementineremote.backend.pairing.PairingStore
import de.qspool.clementineremote.backend.pairing.PskSocket
import de.qspool.clementineremote.backend.pairing.RemoteKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Unit tests for paired server matching, progress row merging, and earlier-address filtering. */
@RunWith(RobolectricTestRunner::class)
class ConnectListTest {

    private fun storeWithZem(): PairingStore {
        val store = PairingStore(RuntimeEnvironment.getApplication())
        store.put(Pairing("zem-id", "AAAAAAAAAAAAAAAAAAAAAA", ByteArray(32), PskSocket.X25519MLKEM768))
        store.rememberAddress("zem-id", "192.168.1.20", 5500)
        return store
    }

    @Test
    fun pairedServerMatchesByZeroconfTagEvenAtNewAddress() {
        val store = storeWithZem()
        val server = Server("living-room", "192.168.1.99", 5501, tag = RemoteKeys.zeroconfTag("zem-id"))
        val marked = ConnectList.withPairedStatus(listOf(server), store)
        assertTrue(marked.single().paired)
    }

    @Test
    fun unpairedServerWithUnknownTagIsNotPaired() {
        val store = storeWithZem()
        val server = Server("study", "192.168.1.21", 5500, tag = RemoteKeys.zeroconfTag("marvin-id"))
        val marked = ConnectList.withPairedStatus(listOf(server), store)
        assertFalse(marked.single().paired)
    }

    @Test
    fun mismatchedTagIsNotPairedEvenWhenAddressAndPortMatch() {
        val store = storeWithZem()
        val server = Server("living-room", "192.168.1.20", 5500, tag = RemoteKeys.zeroconfTag("other-id"))
        val marked = ConnectList.withPairedStatus(listOf(server), store)
        assertFalse(marked.single().paired)
    }

    @Test
    fun serverWithoutTagFallsBackToAddressAndPort() {
        val store = storeWithZem()
        val matching = Server("living-room", "192.168.1.20", 5500, tag = null)
        val wrongPort = Server("living-room-2", "192.168.1.20", 5501, tag = null)
        val wrongHost = Server("kitchen", "192.168.1.25", 5500, tag = "")
        val marked = ConnectList.withPairedStatus(listOf(matching, wrongPort, wrongHost), store)
        assertTrue(marked[0].paired)
        assertFalse(marked[1].paired)
        assertFalse(marked[2].paired)
    }

    @Test
    fun matchesListedComputerByAddressAndPort() {
        val servers = listOf(
            Server("living-room", "192.168.1.20", 5500, paired = true),
            Server("study", "192.168.1.21", 5501, paired = false),
        )
        val rows = ConnectList.rows(
            servers,
            ConnectProgress(R.string.connect_connecting, "192.168.1.21", 5501, "study"),
        )
        assertEquals(2, rows.size)
        assertFalse(rows[0].busy)
        assertTrue(rows[1].busy)
        assertFalse(rows[1].temporary)
        assertEquals(R.string.connect_connecting, rows[1].progressMessage)
    }

    @Test
    fun doesNotMatchListedComputerWithDifferentPort() {
        val servers = listOf(Server("living-room", "192.168.1.20", 5500, paired = true))
        val rows = ConnectList.rows(
            servers,
            ConnectProgress(R.string.connect_connecting, "192.168.1.20", 5501, null),
        )
        assertEquals(2, rows.size)
        assertTrue(rows[0].temporary)
        assertEquals("192.168.1.20", rows[0].name)
        assertEquals(5501, rows[0].port)
        assertFalse(rows[1].busy)
    }

    @Test
    fun prependsTemporaryRowWhenUnlistedAndMergesOnceDiscovered() {
        val progress = ConnectProgress(R.string.connect_pairing, "192.168.1.20", 5500, "living-room")

        val before = ConnectList.rows(emptyList(), progress)
        assertEquals(1, before.size)
        assertTrue(before[0].temporary)
        assertEquals("living-room", before[0].name)
        assertEquals(R.string.connect_pairing, before[0].progressMessage)

        val discovered = listOf(Server("Living Room", "192.168.1.20", 5500))
        val after = ConnectList.rows(discovered, progress)
        assertEquals(1, after.size)
        assertFalse(after[0].temporary)
        assertEquals("Living Room", after[0].name)
        assertEquals(R.string.connect_pairing, after[0].progressMessage)

        val ended = ConnectList.rows(emptyList(), null)
        assertTrue(ended.isEmpty())
    }

    @Test
    fun usedBeforeDoesNotHidePrefilledAddressBeforeEditing() {
        val known = listOf("192.168.1.20", "192.168.1.21", "10.0.0.5")
        assertEquals(known, ConnectList.usedBefore(known, typed = "192.168.1.20", edited = false))
    }

    @Test
    fun usedBeforeFiltersAsYouTypeAndHidesExactMatchAfterEditing() {
        val known = listOf("192.168.1.20", "192.168.1.21", "10.0.0.5", "a", "b", "c")
        assertEquals(
            listOf("192.168.1.20", "192.168.1.21"),
            ConnectList.usedBefore(known, typed = "192.168", edited = true),
        )
        assertTrue(ConnectList.usedBefore(known, typed = "192.168.1.20", edited = true).isEmpty())
        assertEquals(5, ConnectList.usedBefore(known, typed = "", edited = true).size)
    }
}
