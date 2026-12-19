package de.qspool.clementineremote.backend.pairing

import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ClientPlatform
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Message
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ReasonDisconnect
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestPair
import org.bouncycastle.tls.TlsException
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress

/** How pairing with a Clementine went. */
sealed class PairingResult {
    /** Paired: [pairing] is what to store. */
    class Paired(val pairing: Pairing) : PairingResult()

    /** Nothing answered, or the connection dropped before TLS got anywhere. */
    object CantConnect : PairingResult()

    /** The handshake failed: a wrong or expired code, or not that Clementine. */
    object CodeNotTaken : PairingResult()

    /** Clementine took the code but refused to pair, as an expired code does. */
    object Refused : PairingResult()

    /** Paired with a Clementine other than the one the link named. Nothing was stored. */
    object OtherServer : PairingResult()
}

/**
 * Pairs this phone with a Clementine over its pairing code or link, as "Pairing" in Clementine's
 * docs/remote-protocol.md describes: a TLS handshake with [Psk] made from the code, then
 * REQUEST_PAIR, answered with PAIRED and this phone's device secret.
 */
object PairingClient {
    private const val TIMEOUT_MS = 10_000
    private const val MAX_FRAME_BYTES = 64 * 1024

    /**
     * Pairs over [psk], which is the code's or the link's. With [expectedServerId] from a link, a
     * different Clementine's answer is refused. [replacesDeviceId] is the device id this phone held
     * for the same Clementine, if any, so Clementine replaces that record. Blocks: call it off the
     * main thread.
     */
    fun pair(
        host: String,
        port: Int,
        psk: Psk,
        clientName: String,
        expectedServerId: String? = null,
        replacesDeviceId: String? = null,
    ): PairingResult {
        val socket = PskSocket { psk }
        try {
            try {
                socket.connect(InetSocketAddress(host, port), TIMEOUT_MS)
            } catch (e: TlsException) {
                return PairingResult.CodeNotTaken
            } catch (e: IOException) {
                return PairingResult.CantConnect
            }
            socket.soTimeout = TIMEOUT_MS
            val out = DataOutputStream(socket.getOutputStream())
            val input = DataInputStream(socket.getInputStream())

            val request = RequestPair.newBuilder()
                .setClientName(clientName)
                .setPlatform(ClientPlatform.CLIENT_PLATFORM_ANDROID)
            if (replacesDeviceId != null) request.replacesDeviceId = replacesDeviceId
            write(out, Message.newBuilder().setType(MsgType.REQUEST_PAIR).setRequestPair(request).build())

            val reply = read(input) ?: return PairingResult.CantConnect
            if (reply.type == MsgType.DISCONNECT) {
                return if (reply.responseDisconnect.reasonDisconnect == ReasonDisconnect.Pairing_Refused) {
                    PairingResult.Refused
                } else {
                    PairingResult.CantConnect
                }
            }
            if (reply.type != MsgType.PAIRED) return PairingResult.CantConnect
            val paired = reply.responsePaired
            val secret = paired.deviceSecret.toByteArray()
            if (secret.size != RemoteKeys.KEY_SIZE || paired.deviceId.isEmpty() || paired.serverId.isEmpty()) {
                return PairingResult.CantConnect
            }
            if (expectedServerId != null && paired.serverId != expectedServerId) return PairingResult.OtherServer
            return PairingResult.Paired(Pairing(paired.serverId, paired.deviceId, secret, socket.negotiatedGroup))
        } catch (e: IOException) {
            return PairingResult.CantConnect
        } finally {
            try {
                socket.close()
            } catch (e: IOException) {
                // Done with it either way.
            }
        }
    }

    /**
     * Asks the Clementine at [host] and [port] for a new device secret, over [pairing]'s own key,
     * as "Re-keying and new algorithms" in Clementine's docs/remote-protocol.md describes. Returns
     * the pairing to store, or null if the connection didn't use a group stronger than the one
     * the secret came over (see [Pairing.shouldRekeyOver]), or anything went wrong. Clementine keeps taking the old secret until a handshake uses the new one, so failing
     * here loses nothing. Blocks: call it off the main thread.
     */
    fun rekey(host: String, port: Int, pairing: Pairing): Pairing? {
        val socket = PskSocket { pairing.newPsk() }
        try {
            socket.connect(InetSocketAddress(host, port), TIMEOUT_MS)
            if (!pairing.shouldRekeyOver(socket.negotiatedGroup)) return null
            socket.soTimeout = TIMEOUT_MS
            val request = RequestPair.newBuilder().setPlatform(ClientPlatform.CLIENT_PLATFORM_ANDROID)
            write(
                DataOutputStream(socket.getOutputStream()),
                Message.newBuilder().setType(MsgType.REQUEST_PAIR).setRequestPair(request).build(),
            )
            val reply = read(DataInputStream(socket.getInputStream())) ?: return null
            if (reply.type != MsgType.PAIRED) return null
            val paired = reply.responsePaired
            val secret = paired.deviceSecret.toByteArray()
            // The same record, in the same Clementine, with a new secret.
            if (secret.size != RemoteKeys.KEY_SIZE || paired.deviceId != pairing.deviceId ||
                paired.serverId != pairing.serverId
            ) {
                return null
            }
            return Pairing(pairing.serverId, pairing.deviceId, secret, socket.negotiatedGroup)
        } catch (e: IOException) {
            return null
        } finally {
            try {
                socket.close()
            } catch (e: IOException) {
                // Done with it either way.
            }
        }
    }

    private fun write(out: DataOutputStream, message: Message) {
        val bytes = message.toByteArray()
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    private fun read(input: DataInputStream): Message? {
        val length = input.readInt()
        if (length < 0 || length > MAX_FRAME_BYTES) return null
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return Message.parseFrom(bytes)
    }
}
