package de.qspool.clementineremote.backend.pairing

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The derivations match Clementine's. The vectors are the ones in Clementine's
 * tests/remotepairing_test.cpp, computed separately in Python from docs/remote-protocol.md.
 */
class RemoteKeysTest {

    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun bytes(from: Int, count: Int) = ByteArray(count) { (from + it).toByte() }

    private val words: Set<String> =
        File("src/main/assets/pairingwords.txt").inputStream().use { RemoteKeys.readPairingWords(it) }

    @Test
    fun hkdfMatchesRfc5869TestCase3() {
        assertArrayEquals(
            hex("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8"),
            RemoteKeys.hkdf(ByteArray(0), ByteArray(22) { 0x0b }, 42),
        )
    }

    @Test
    fun pairingKeyComesFromTheCanonicalCode() {
        assertArrayEquals(
            hex("58d76f908c6238941c5f455faea49fc3eea0eaa85818d53c05e29effa85418d8"),
            RemoteKeys.pairingKey("mango-dime-prong-bok-canon-stung-clash-panda"),
        )
    }

    @Test
    fun linkKeyComesFromTheLinkSecret() {
        assertArrayEquals(
            hex("2a4a5e0c7234badf52c149b9287b69d5dab6b355416cf278e3220325aeedc21f"),
            RemoteKeys.linkKey(bytes(0, 32)),
        )
    }

    @Test
    fun deviceKeysComeFromTheSecret() {
        val secret = bytes(0, 32)
        assertArrayEquals(
            hex("da170f72d5f6d4e691601317a2d5ccdc0fbf014fc1c285690e5602ea1597b238"),
            RemoteKeys.devicePsk(secret),
        )
        assertArrayEquals(
            hex("c6eeb6899162a061234a4705de119d6e145107acc48d93998c4bcc6e9db3d46e"),
            RemoteKeys.identityKey(secret),
        )
        assertArrayEquals(
            hex("17a9699cce139a386243938d8c2e2d4bd78bfa1c5c42f13c36a7af4fe4922c61"),
            RemoteKeys.pushKey(secret),
        )
        assertEquals(
            "d1:ICEiIyQlJicoKSorLC0uLw.sxak4TIoD-Ytp_6yfOlpZw",
            RemoteKeys.deviceIdentity(secret, bytes(32, 16)),
        )
    }

    @Test
    fun eachConnectionHasItsOwnIdentity() {
        val secret = bytes(0, 32)
        val first = RemoteKeys.newDeviceIdentity(secret)
        val second = RemoteKeys.newDeviceIdentity(secret)
        assertNotEquals(first, second)
        assertEquals(48, first.length)
        assertEquals(48, second.length)
    }

    @Test
    fun zeroconfTagComesFromTheServerId() {
        assertEquals("7tMkv-aeCxp20LT8", RemoteKeys.zeroconfTag("0b5c2f3e-7a41-4d8e-9c1f-2a6b8d4e0f13"))
    }

    @Test
    fun wordsAreTheShortListWithoutYoYo() {
        assertEquals(1295, words.size)
        assertTrue("acid" in words && "zoom" in words && "yo-yo" !in words)
    }

    @Test
    fun typedCodesBecomeCanonical() {
        val canonical = "mango-dime-prong-bok-canon-stung-clash-panda"
        assertEquals(canonical, RemoteKeys.canonicalPairingCode(canonical, words))
        assertEquals(
            canonical,
            RemoteKeys.canonicalPairingCode("  Mango dime PRONG bok\ncanon - stung clash panda ", words),
        )
        assertEquals(
            canonical,
            RemoteKeys.canonicalPairingCode("mango1dime.prong_bok\u00a0canon\u2014stung,clash panda", words),
        )
        // Seven words, nine words, a word that isn't in the list, and letters that aren't ASCII: a
        // dotted capital I isn't "i".
        assertNull(RemoteKeys.canonicalPairingCode("mango dime prong bok canon stung clash", words))
        assertNull(RemoteKeys.canonicalPairingCode("$canonical acid", words))
        assertNull(RemoteKeys.canonicalPairingCode("mango dime prong bok canon stung clash pandas", words))
        assertNull(RemoteKeys.canonicalPairingCode("mango dime prong bok canon stung clash pand\u0130", words))
        assertNull(RemoteKeys.canonicalPairingCode("m\u00e1ngo dime prong bok canon stung clash panda", words))
    }

    @Test
    fun base64UrlIsUnpaddedAndCanonical() {
        assertEquals("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8", Base64Url.encode(bytes(0, 32)))
        assertArrayEquals(bytes(0, 32), Base64Url.decode("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"))
        assertArrayEquals(bytes(32, 16), Base64Url.decode("ICEiIyQlJicoKSorLC0uLw"))
        // Padding, other alphabets, and spare bits that are set.
        assertNull(Base64Url.decode("ICEiIyQlJicoKSorLC0uLw=="))
        assertNull(Base64Url.decode("ICEiIyQlJicoKSorLC0u/w"))
        assertNull(Base64Url.decode("ICEiIyQlJicoKSorLC0uLx"))
    }
}
