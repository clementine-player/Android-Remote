package de.qspool.clementineremote.backend.push

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.qspool.clementineremote.backend.pairing.Base64Url
import de.qspool.clementineremote.backend.pairing.Pairing
import de.qspool.clementineremote.backend.pairing.PairingStore
import de.qspool.clementineremote.backend.pairing.PskSocket
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.PushReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Pushes open as Clementine seals them. The nudge is the example in Clementine's
 * docs/remote-protocol.md: count 1, sealed under the push key of the secret 0, 1, ..., 31.
 */
@RunWith(RobolectricTestRunner::class)
class PushNudgesTest {

    private val secret = ByteArray(32) { it.toByte() }
    private val sealed = Base64Url.decode("ICEiIyQlJicoKSorQAi5EOi9PVQqDxLkdLctueTNV_U8hSGeJp-v")!!
    private val store = PairingStore(ApplicationProvider.getApplicationContext<Context>())

    private fun pairing(serverId: String, secret: ByteArray) =
        Pairing(serverId, "AAAAAAAAAAAAAAAAAAAAAA", secret, PskSocket.X25519)

    @Test
    fun opensWhatClementineSeals() {
        val nudge = PushNudges.open(sealed, secret)!!
        assertEquals(1, nudge.count)
        assertEquals(PushReason.PUSH_REASON_SYNC_EDITS, nudge.reason)
    }

    @Test
    fun opensNothingElse() {
        assertNull(PushNudges.open(sealed, ByteArray(32)))
        for (i in listOf(0, 12, sealed.size - 1)) {
            val changed = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull("byte $i", PushNudges.open(changed, secret))
        }
        assertNull(PushNudges.open(sealed.copyOf(27), secret))
        assertNull(PushNudges.open(ByteArray(0), secret))
    }

    @Test
    fun findsTheClementineThatSentItOnce() {
        store.put(pairing("marvin", ByteArray(32)))
        assertNull(PushNudges.take(sealed, store))
        store.put(pairing("zem", secret))
        assertEquals("zem", PushNudges.take(sealed, store))
        // The same push again, such as from someone who kept it.
        assertNull(PushNudges.take(sealed, store))
    }

    @Test
    fun opensAPushSealedBeforeARekey() {
        val old = pairing("zem", secret)
        store.put(old)
        store.putRekeyed(pairing("zem", ByteArray(32) { 9 }), old)
        assertEquals("zem", PushNudges.take(sealed, store))
    }
}
