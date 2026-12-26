package de.qspool.clementineremote.backend.pairing

import java.io.InputStream
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The keys and PSK identities a phone uses to connect to Clementine over TLS 1.3 with a pre-shared
 * key, as "Keys" in Clementine's docs/remote-protocol.md describes. Each derivation here is checked
 * against vectors computed separately from that document.
 */
object RemoteKeys {
    /** Every key and secret, and the HKDF output, is this long. */
    const val KEY_SIZE = 32

    /** The nonce and tag in a device identity are each this long. */
    const val IDENTITY_PART_SIZE = 16

    /** Words in a pairing code. */
    const val PAIRING_CODE_WORDS = 8

    /** The PSK identity for pairing with the typed words. */
    const val PAIRING_IDENTITY = "p1"

    /** The PSK identity for pairing from a QR code's link. */
    const val LINK_IDENTITY = "l1"

    private const val DEVICE_PREFIX = "d1:"
    private const val PAIRING_SALT = "clementine-remote-pairing-v1"
    private const val LINK_SALT = "clementine-remote-pairing-link-v1"
    private const val DEVICE_PSK_SALT = "clementine-remote-device-psk-v1"
    private const val IDENTITY_KEY_SALT = "clementine-remote-device-identity-v1"
    private const val PUSH_SALT = "clementine-remote-device-push-v1"
    private const val ZEROCONF_SALT = "clementine-remote-zeroconf-v1"
    private const val ZEROCONF_TAG_SIZE = 12

    /** HKDF-SHA256 (RFC 5869), Extract then Expand, with empty info. */
    fun hkdf(salt: ByteArray, ikm: ByteArray, length: Int): ByteArray {
        val prk = hmac(salt, ikm)
        val okm = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            previous = hmac(prk, previous + byteArrayOf(counter.toByte()))
            val n = minOf(previous.size, length - offset)
            System.arraycopy(previous, 0, okm, offset, n)
            offset += n
            counter++
        }
        return okm
    }

    /** The pairing PSK for a pairing code in canonical form. */
    fun pairingKey(canonicalCode: String): ByteArray =
        hkdf(PAIRING_SALT.toByteArray(), canonicalCode.toByteArray(Charsets.UTF_8), KEY_SIZE)

    /** The link PSK for the link secret in a QR code. */
    fun linkKey(linkSecret: ByteArray): ByteArray = hkdf(LINK_SALT.toByteArray(), linkSecret, KEY_SIZE)

    /** The TLS PSK on every connection by a paired phone. */
    fun devicePsk(secret: ByteArray): ByteArray = hkdf(DEVICE_PSK_SALT.toByteArray(), secret, KEY_SIZE)

    /** The key that a device identity's tag is made with. */
    fun identityKey(secret: ByteArray): ByteArray = hkdf(IDENTITY_KEY_SALT.toByteArray(), secret, KEY_SIZE)

    /** The key that a push from Clementine to this phone is sealed with: see [PushNudges]. */
    fun pushKey(secret: ByteArray): ByteArray = hkdf(PUSH_SALT.toByteArray(), secret, KEY_SIZE)

    /** The first [IDENTITY_PART_SIZE] bytes of HMAC-SHA256([identityKey], [nonce]). */
    fun identityTag(identityKey: ByteArray, nonce: ByteArray): ByteArray =
        hmac(identityKey, nonce).copyOf(IDENTITY_PART_SIZE)

    /** The device identity for [secret] with [nonce]: `d1:`, the nonce, `.` and the tag. */
    fun deviceIdentity(secret: ByteArray, nonce: ByteArray): String =
        DEVICE_PREFIX + Base64Url.encode(nonce) + "." + Base64Url.encode(identityTag(identityKey(secret), nonce))

    /** A device identity with a new random nonce, as each connection gets. */
    fun newDeviceIdentity(secret: ByteArray, random: SecureRandom = SecureRandom()): String {
        val nonce = ByteArray(IDENTITY_PART_SIZE)
        random.nextBytes(nonce)
        return deviceIdentity(secret, nonce)
    }

    /** The tag Clementine publishes as `sid` in its Zeroconf TXT record for [serverId]. */
    fun zeroconfTag(serverId: String): String =
        Base64Url.encode(
            hkdf(ZEROCONF_SALT.toByteArray(), serverId.toByteArray(Charsets.UTF_8), KEY_SIZE)
                .copyOf(ZEROCONF_TAG_SIZE),
        )

    /**
     * [typed] as the canonical form that goes into [pairingKey]: lower case, one hyphen between
     * words. Any run of characters other than ASCII letters separates words, and only ASCII letters
     * are lower-cased, whatever the locale. Null unless it is [PAIRING_CODE_WORDS] words from [words].
     */
    fun canonicalPairingCode(typed: String, words: Set<String>): String? {
        val found = mutableListOf<String>()
        val word = StringBuilder()
        fun endWord() {
            if (word.isNotEmpty()) found += word.toString()
            word.setLength(0)
        }
        for (c in typed) {
            when (c) {
                in 'a'..'z' -> word.append(c)
                in 'A'..'Z' -> word.append(c + ('a' - 'A'))
                else -> endWord()
            }
        }
        endWord()
        if (found.size != PAIRING_CODE_WORDS || !found.all { it in words }) return null
        return found.joinToString("-")
    }

    /** The words pairing codes are made of, one to a line, as in the app's assets. */
    fun readPairingWords(input: InputStream): Set<String> =
        input.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // An empty salt is a key of zeros, as RFC 5869 says.
        mac.init(SecretKeySpec(if (key.isEmpty()) ByteArray(32) else key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}

/** Unpadded base64url, which identities and pairing links use. java.util.Base64 needs API 26. */
object Base64Url {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun encode(bytes: ByteArray): String {
        val out = StringBuilder((bytes.size * 4 + 2) / 3)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xff
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xff else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xff else 0
            out.append(ALPHABET[b0 shr 2])
            out.append(ALPHABET[((b0 and 3) shl 4) or (b1 shr 4)])
            if (i + 1 < bytes.size) out.append(ALPHABET[((b1 and 15) shl 2) or (b2 shr 6)])
            if (i + 2 < bytes.size) out.append(ALPHABET[b2 and 63])
            i += 3
        }
        return out.toString()
    }

    /** The bytes [text] encodes, or null unless it's their one canonical spelling. */
    fun decode(text: String): ByteArray? {
        if (text.length % 4 == 1) return null
        var bits = 0
        var count = 0
        val out = java.io.ByteArrayOutputStream(text.length * 3 / 4)
        for (c in text) {
            val v = ALPHABET.indexOf(c)
            if (v < 0) return null
            bits = (bits shl 6) or v
            count += 6
            if (count >= 8) {
                count -= 8
                out.write((bits shr count) and 0xff)
            }
        }
        val bytes = out.toByteArray()
        return if (encode(bytes) == text) bytes else null
    }
}
