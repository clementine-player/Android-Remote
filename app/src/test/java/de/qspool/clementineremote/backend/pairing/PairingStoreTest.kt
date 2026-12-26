package de.qspool.clementineremote.backend.pairing

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The phone keeps one device secret per Clementine, in the preferences the backup rules name. */
@RunWith(RobolectricTestRunner::class)
class PairingStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val secret = ByteArray(32) { it.toByte() }

    @Test
    fun keepsAPairingPerServerId() {
        val store = PairingStore(context)
        store.put(Pairing("zem", "AAAAAAAAAAAAAAAAAAAAAA", secret, PskSocket.X25519MLKEM768))
        store.put(Pairing("marvin", "BBBBBBBBBBBBBBBBBBBBBB", ByteArray(32), PskSocket.X25519))

        // Read back from the file, as after a restart or a restore.
        val again = PairingStore(context.getSharedPreferences(PairingStore.FILE, Context.MODE_PRIVATE))
        val zem = again.get("zem")!!
        assertEquals("AAAAAAAAAAAAAAAAAAAAAA", zem.deviceId)
        assertArrayEquals(secret, zem.secret)
        assertEquals(PskSocket.X25519MLKEM768, zem.deliveredOverGroup)
        assertEquals(setOf("zem", "marvin"), again.serverIds().toSet())
        assertNull(again.get("someone-else"))
    }

    @Test
    fun pairingAgainReplacesTheSecret() {
        val store = PairingStore(context)
        store.put(Pairing("zem", "AAAAAAAAAAAAAAAAAAAAAA", ByteArray(32), PskSocket.X25519))
        store.put(Pairing("zem", "CCCCCCCCCCCCCCCCCCCCCC", secret, PskSocket.X25519MLKEM768))
        assertEquals("CCCCCCCCCCCCCCCCCCCCCC", store.get("zem")!!.deviceId)
        assertEquals(listOf("zem"), store.serverIds())
    }

    @Test
    fun aServerThatOfferedTlsIsRememberedAfterItsSecretIsForgotten() {
        val store = PairingStore(context)
        assertFalse(store.offersTls("zem"))
        store.markOffersTls("zem")
        assertTrue(store.offersTls("zem"))

        store.put(Pairing("marvin", "AAAAAAAAAAAAAAAAAAAAAA", secret, 0))
        store.forget("marvin")
        assertNull(store.get("marvin"))
        // Having paired is having seen it offer encryption: the phone never goes back to the clear.
        assertTrue(store.offersTls("marvin"))
    }

    @Test
    fun remembersWhichServerAnsweredAtAnAddress() {
        val store = PairingStore(context)
        assertNull(store.pairingAt("192.168.1.20", 5500))
        store.put(Pairing("zem", "AAAAAAAAAAAAAAAAAAAAAA", secret, PskSocket.X25519MLKEM768))
        store.rememberAddress("zem", "192.168.1.20", 5500)
        store.rememberAddress("zem", "Zem.local", 5500)
        store.rememberAddress("marvin", "fd00::20", 5500)

        assertEquals("zem", store.pairingAt("192.168.1.20", 5500)!!.serverId)
        assertEquals("zem", store.serverIdAt("zem.LOCAL", 5500))
        assertEquals("marvin", store.serverIdAt("fd00::20", 5500))
        // Another port is another Clementine, perhaps.
        assertNull(store.serverIdAt("192.168.1.20", 5501))
        // marvin answered there, but this phone holds no secret for it.
        assertNull(store.pairingAt("fd00::20", 5500))
        assertEquals(listOf("zem"), store.serverIds())
    }

    @Test
    fun aSecretIsRekeyedOnlyOverAStrongerGroup() {
        val overX25519 = Pairing("zem", "AAAAAAAAAAAAAAAAAAAAAA", secret, PskSocket.X25519)
        assertTrue(overX25519.shouldRekeyOver(PskSocket.X25519MLKEM768))
        assertFalse(overX25519.shouldRekeyOver(PskSocket.X25519))
        val overHybrid = Pairing("zem", "AAAAAAAAAAAAAAAAAAAAAA", secret, PskSocket.X25519MLKEM768)
        assertFalse(overHybrid.shouldRekeyOver(PskSocket.X25519MLKEM768))
        // A pairing stored before the group was noted.
        val unknown = Pairing("zem", "AAAAAAAAAAAAAAAAAAAAAA", secret, 0)
        assertTrue(unknown.shouldRekeyOver(PskSocket.X25519MLKEM768))
        assertTrue(unknown.shouldRekeyOver(PskSocket.X25519))
        // A group this phone doesn't offer, such as P-256, or none, never re-keys.
        assertFalse(overX25519.shouldRekeyOver(23))
        assertFalse(unknown.shouldRekeyOver(0))
    }

    @Test
    fun theGroupsAreRankedStrongestFirst() {
        assertEquals(0, PskSocket.rank(PskSocket.X25519MLKEM768))
        assertEquals(1, PskSocket.rank(PskSocket.X25519))
        assertEquals(null, PskSocket.rank(23))
    }

    @Test
    fun aNewSecretReplacesOnlyTheOneItWasAskedFor() {
        val store = PairingStore(context)
        val old = Pairing("zem", "AAAAAAAAAAAAAAAAAAAAAA", secret, PskSocket.X25519)
        store.put(old)
        val rekeyed = Pairing("zem", "AAAAAAAAAAAAAAAAAAAAAA", ByteArray(32) { 9 }, PskSocket.X25519MLKEM768)
        assertTrue(store.putRekeyed(rekeyed, old))
        assertArrayEquals(rekeyed.secret, store.get("zem")!!.secret)
        assertEquals(PskSocket.X25519MLKEM768, store.get("zem")!!.deliveredOverGroup)

        // Paired again while re-keying: the new pairing stays.
        val again = Pairing("zem", "CCCCCCCCCCCCCCCCCCCCCC", ByteArray(32) { 3 }, PskSocket.X25519MLKEM768)
        store.put(again)
        assertFalse(store.putRekeyed(rekeyed, old))
        assertEquals("CCCCCCCCCCCCCCCCCCCCCC", store.get("zem")!!.deviceId)
    }

    @Test
    fun takesEachPushOnceAndInOrder() {
        val store = PairingStore(context)
        assertFalse(store.takePush("zem", 1))
        store.put(Pairing("zem", "AAAAAAAAAAAAAAAAAAAAAA", secret, PskSocket.X25519))
        assertEquals(0, store.lastPushCount("zem"))
        assertTrue(store.takePush("zem", 5))
        assertFalse(store.takePush("zem", 5))
        assertFalse(store.takePush("zem", 4))
        assertEquals(5, PairingStore(context).lastPushCount("zem"))

        // Clementine starts counting again when the phone pairs again.
        store.put(Pairing("zem", "CCCCCCCCCCCCCCCCCCCCCC", secret, PskSocket.X25519))
        assertEquals(0, store.lastPushCount("zem"))
    }

    @Test
    fun keepsTheSecretBeforeARekeyUntilTheNewOneIsUsed() {
        val store = PairingStore(context)
        val old = Pairing("zem", "AAAAAAAAAAAAAAAAAAAAAA", secret, PskSocket.X25519)
        store.put(old)
        store.takePush("zem", 5)
        val rekeyed = Pairing("zem", "AAAAAAAAAAAAAAAAAAAAAA", ByteArray(32) { 9 }, PskSocket.X25519MLKEM768)
        store.putRekeyed(rekeyed, old)

        fun secrets() = store.pushSecrets("zem").map { it.toList() }
        assertEquals(listOf(rekeyed.secret.toList(), secret.toList()), secrets())
        // The count carries on, and taking a push leaves both secrets.
        assertEquals(5, store.lastPushCount("zem"))
        assertTrue(store.takePush("zem", 6))
        assertEquals(2, secrets().size)

        // The new secret never reached Clementine, so the phone may still connect with the old one.
        store.connectedWithKey("zem", RemoteKeys.devicePsk(secret))
        assertEquals(2, secrets().size)
        store.connectedWithKey("zem", RemoteKeys.devicePsk(rekeyed.secret))
        assertEquals(listOf(rekeyed.secret.toList()), secrets())
        assertEquals(6, store.lastPushCount("zem"))
    }

    @Test
    fun knowsEveryAddressAServerAnsweredAt() {
        val store = PairingStore(context)
        store.rememberAddress("zem", "192.168.1.20", 5500)
        store.rememberAddress("zem", "fd00::20", 5501)
        store.rememberAddress("marvin", "192.168.1.30", 5500)
        assertEquals(setOf("192.168.1.20" to 5500, "fd00::20" to 5501), store.addressesOf("zem").toSet())
        assertEquals(emptyList<Pair<String, Int>>(), store.addressesOf("someone-else"))
    }
}
