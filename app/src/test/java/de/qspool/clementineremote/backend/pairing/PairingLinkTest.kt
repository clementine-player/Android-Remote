package de.qspool.clementineremote.backend.pairing

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Reads the links Clementine's QR code carries (Clementine's tests/remotepairing_test.cpp makes this one). */
class PairingLinkTest {

    private val link = "clementine-remote://pair?v=1&host=192.168.1.20&host=fd00::20" +
        "&host=zem.local&port=5500&id=0b5c2f3e-7a41-4d8e-9c1f-2a6b8d4e0f13" +
        "&secret=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"

    @Test
    fun readsClementinesLink() {
        val parsed = PairingLink.fromUri(link)
        assertNotNull(parsed)
        parsed!!
        assertEquals(listOf("192.168.1.20", "fd00::20", "zem.local"), parsed.hosts)
        assertEquals(5500, parsed.port)
        assertEquals("0b5c2f3e-7a41-4d8e-9c1f-2a6b8d4e0f13", parsed.serverId)
        assertArrayEquals(ByteArray(32) { it.toByte() }, parsed.linkSecret)
    }

    @Test
    fun percentEncodingAndUnknownParametersAreFine() {
        val parsed = PairingLink.fromUri(
            "CLEMENTINE-REMOTE://pair?v=1&future=yes&host=fd00%3A%3A20&port=5500&id=abc" +
                "&secret=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8",
        )
        assertEquals(listOf("fd00::20"), parsed?.hosts)
    }

    @Test
    fun refusesWhatIsntAUsableLink() {
        fun without(param: String) = link.replace(Regex("&?$param=[^&]*"), "").replace("?&", "?")
        assertNull(PairingLink.fromUri(link.replace("v=1", "v=2")))
        assertNull(PairingLink.fromUri(without("v")))
        assertNull(PairingLink.fromUri(without("host")))
        assertNull(PairingLink.fromUri(without("port")))
        assertNull(PairingLink.fromUri(without("id")))
        assertNull(PairingLink.fromUri(without("secret")))
        assertNull(PairingLink.fromUri(link.replace("port=5500", "port=70000")))
        // A short secret, padding, and another scheme or host.
        assertNull(PairingLink.fromUri(link.replace("Hh8", "Hh")))
        assertNull(PairingLink.fromUri(link + "="))
        assertNull(PairingLink.fromUri(link.replace("clementine-remote://", "http://")))
        assertNull(PairingLink.fromUri(link.replace("://pair", "://connect")))
        assertNull(PairingLink.fromUri("not a link"))
    }

    @Test
    fun theQueryReadsTheSameOnAnotherScheme() {
        val parsed = PairingLink.fromQuery(link.substringAfter('?'))
        assertEquals(5500, parsed?.port)
    }
}
