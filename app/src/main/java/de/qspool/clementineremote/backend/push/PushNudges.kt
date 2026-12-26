package de.qspool.clementineremote.backend.push

import com.google.protobuf.InvalidProtocolBufferException
import de.qspool.clementineremote.backend.pairing.PairingStore
import de.qspool.clementineremote.backend.pairing.RemoteKeys
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.PushNudge
import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter

/**
 * Opens the pushes Clementine wakes this phone with, as "Waking a phone" in its
 * docs/remote-protocol.md describes. A push carries a nudge: a count and a reason, sealed with a
 * key only this phone and that Clementine have, so that the services passing it on can't read it,
 * make one, or wake the phone with an old one.
 */
object PushNudges {
    private const val NONCE_SIZE = 12
    private const val TAG_SIZE = 16

    /**
     * Opens [sealed] with the key of each Clementine in [pairings], and takes it: the server id of
     * the one that sent it, or null if none opens it, or if its count isn't higher than the last one
     * taken from that Clementine.
     */
    fun take(sealed: ByteArray, pairings: PairingStore): String? {
        for (serverId in pairings.serverIds()) {
            for (secret in pairings.pushSecrets(serverId)) {
                val nudge = open(sealed, secret) ?: continue
                return serverId.takeIf { pairings.takePush(serverId, nudge.count) }
            }
        }
        return null
    }

    /**
     * The nudge in [sealed], a 12-byte nonce, the ciphertext and a 16-byte tag, if the push key of
     * [secret] opens it.
     */
    fun open(sealed: ByteArray, secret: ByteArray): PushNudge? {
        if (sealed.size < NONCE_SIZE + TAG_SIZE) return null
        val cipher = ChaCha20Poly1305()
        cipher.init(
            false,
            AEADParameters(KeyParameter(RemoteKeys.pushKey(secret)), TAG_SIZE * 8, sealed.copyOf(NONCE_SIZE)),
        )
        val plain = ByteArray(sealed.size - NONCE_SIZE - TAG_SIZE)
        return try {
            val written = cipher.processBytes(sealed, NONCE_SIZE, sealed.size - NONCE_SIZE, plain, 0)
            cipher.doFinal(plain, written)
            PushNudge.parseFrom(plain)
        } catch (e: InvalidCipherTextException) {
            null
        } catch (e: InvalidProtocolBufferException) {
            null
        }
    }
}
