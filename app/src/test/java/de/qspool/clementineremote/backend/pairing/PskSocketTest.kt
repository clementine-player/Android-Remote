package de.qspool.clementineremote.backend.pairing

import com.google.protobuf.ByteString
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ClientPlatform
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Message
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ReasonDisconnect
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseDisconnect
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponsePaired
import org.bouncycastle.tls.BasicTlsPSKExternal
import org.bouncycastle.tls.CipherSuite
import org.bouncycastle.tls.DefaultTlsServer
import org.bouncycastle.tls.NamedGroup
import org.bouncycastle.tls.PRFAlgorithm
import org.bouncycastle.tls.ProtocolVersion
import org.bouncycastle.tls.PskIdentity
import org.bouncycastle.tls.TlsPSKExternal
import org.bouncycastle.tls.TlsServerProtocol
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.Vector
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The phone's side of TLS 1.3 with a pre-shared key, against a Bouncy Castle server that takes
 * keys as Clementine does: by identity, with no certificate and only psk_dhe_ke.
 */
class PskSocketTest {

    /** A server taking [keys] by identity, whose connections [session] handles once encrypted. */
    private inner class Server(
        private val keys: (String) -> ByteArray?,
        private val groups: IntArray = intArrayOf(PskSocket.X25519MLKEM768, PskSocket.X25519),
        private val session: (DataInputStream, DataOutputStream) -> Unit,
    ) {
        val socket = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val identities = LinkedBlockingQueue<String>()
        val failures = LinkedBlockingQueue<Exception>()

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (e: IOException) {
                        return@thread
                    }
                    thread(isDaemon = true) {
                        client.use {
                            try {
                                val crypto = BcTlsCrypto(SecureRandom())
                                val tls = TlsServerProtocol(client.getInputStream(), client.getOutputStream())
                                tls.accept(object : DefaultTlsServer(crypto) {
                                    override fun getSupportedVersions(): Array<ProtocolVersion> =
                                        ProtocolVersion.TLSv13.only()

                                    override fun getSupportedCipherSuites(): IntArray =
                                        intArrayOf(CipherSuite.TLS_CHACHA20_POLY1305_SHA256)

                                    override fun getSupportedGroups(): IntArray = groups

                                    override fun getExternalPSK(offered: Vector<*>): TlsPSKExternal? {
                                        for (o in offered) {
                                            val identity = String((o as PskIdentity).identity, Charsets.US_ASCII)
                                            val key = keys(identity) ?: continue
                                            identities += identity
                                            return BasicTlsPSKExternal(
                                                o.identity,
                                                crypto.createSecret(key),
                                                PRFAlgorithm.tls13_hkdf_sha256,
                                            )
                                        }
                                        return null
                                    }
                                })
                                session(DataInputStream(tls.inputStream), DataOutputStream(tls.outputStream))
                                tls.close()
                            } catch (e: Exception) {
                                failures += e
                            }
                        }
                    }
                }
            }
        }

        val port get() = socket.localPort
    }

    private val servers = mutableListOf<Server>()

    private fun server(
        keys: (String) -> ByteArray?,
        groups: IntArray = intArrayOf(PskSocket.X25519MLKEM768, PskSocket.X25519),
        session: (DataInputStream, DataOutputStream) -> Unit,
    ) = Server(keys, groups, session).also { servers += it }

    @After
    fun closeServers() = servers.forEach { it.socket.close() }

    private val secret = ByteArray(32) { it.toByte() }

    private val echo: (DataInputStream, DataOutputStream) -> Unit = { input, out ->
        out.writeInt(input.readInt() + 1)
        out.flush()
    }

    /** Takes the device identity of [secret], however its nonce came out, as Clementine does. */
    private fun devices(vararg secrets: ByteArray): (String) -> ByteArray? = { identity ->
        secrets.firstOrNull { s ->
            identity.startsWith("d1:") &&
                identity == RemoteKeys.deviceIdentity(s, Base64Url.decode(identity.substring(3, 25))!!)
        }?.let { RemoteKeys.devicePsk(it) }
    }

    @Test
    fun aPairedPhoneConnectsWithAFreshIdentityEachTime() {
        val server = server(devices(secret), session = echo)
        val pairing = Pairing("server", "device", secret, PskSocket.X25519MLKEM768)
        repeat(2) {
            PskSocket { pairing.newPsk() }.use { socket ->
                socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), server.port), 5000)
                DataOutputStream(socket.getOutputStream()).apply { writeInt(41); flush() }
                assertEquals(42, DataInputStream(socket.getInputStream()).readInt())
                assertEquals(PskSocket.X25519MLKEM768, socket.negotiatedGroup)
            }
        }
        val first = server.identities.poll(5, TimeUnit.SECONDS)
        val second = server.identities.poll(5, TimeUnit.SECONDS)
        assertTrue(first != second)
    }

    @Test
    fun aServerWithoutTheHybridGroupGetsX25519() {
        val server = server(devices(secret), intArrayOf(PskSocket.X25519), echo)
        PskSocket { Pairing("server", "device", secret, 0).newPsk() }.use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), server.port), 5000)
            assertEquals(NamedGroup.x25519, socket.negotiatedGroup)
        }
    }

    @Test(expected = org.bouncycastle.tls.TlsException::class)
    fun anotherSecretFailsTheHandshake() {
        val server = server(devices(secret), session = echo)
        PskSocket { Pairing("server", "device", ByteArray(32), 0).newPsk() }.use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), server.port), 5000)
        }
    }

    @Test(expected = org.bouncycastle.tls.TlsException::class)
    fun theRightIdentityWithTheWrongKeyFailsTheHandshake() {
        // The server knows the identity, but the key the phone uses isn't the one it names.
        val server = server({ RemoteKeys.devicePsk(secret) }, session = echo)
        PskSocket { Psk(RemoteKeys.newDeviceIdentity(secret), ByteArray(32)) }.use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), server.port), 5000)
        }
    }

    // Pairing.

    private val code = "mango-dime-prong-bok-canon-stung-clash-panda"
    private val serverId = "0b5c2f3e-7a41-4d8e-9c1f-2a6b8d4e0f13"
    private val requests = LinkedBlockingQueue<Message>()

    /** Answers REQUEST_PAIR as Clementine does, with [reply]. */
    private fun clementine(reply: Message): Server = server({ identity ->
        if (identity == RemoteKeys.PAIRING_IDENTITY) RemoteKeys.pairingKey(code) else null
    }) { input, out ->
        val request = ByteArray(input.readInt())
        input.readFully(request)
        requests += Message.parseFrom(request)
        val bytes = reply.toByteArray()
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    private fun paired(serverId: String) = Message.newBuilder()
        .setType(MsgType.PAIRED)
        .setResponsePaired(
            ResponsePaired.newBuilder()
                .setDeviceId("AAAAAAAAAAAAAAAAAAAAAA")
                .setDeviceSecret(ByteString.copyFrom(secret))
                .setServerId(serverId),
        )
        .build()

    private fun pair(server: Server, key: ByteArray = RemoteKeys.pairingKey(code), expectedServerId: String? = serverId) =
        PairingClient.pair(
            "127.0.0.1",
            server.port,
            Psk(RemoteKeys.PAIRING_IDENTITY, key),
            "Pixel 9",
            expectedServerId = expectedServerId,
            replacesDeviceId = "BBBBBBBBBBBBBBBBBBBBBB",
        )

    @Test
    fun pairingGivesTheDeviceSecret() {
        val result = pair(clementine(paired(serverId)))
        assertTrue(result is PairingResult.Paired)
        val pairing = (result as PairingResult.Paired).pairing
        assertEquals(serverId, pairing.serverId)
        assertEquals("AAAAAAAAAAAAAAAAAAAAAA", pairing.deviceId)
        assertArrayEquals(secret, pairing.secret)
        assertEquals(PskSocket.X25519MLKEM768, pairing.deliveredOverGroup)

        val request = requests.poll(5, TimeUnit.SECONDS)!!
        assertEquals(MsgType.REQUEST_PAIR, request.type)
        assertEquals("Pixel 9", request.requestPair.clientName)
        assertEquals(ClientPlatform.CLIENT_PLATFORM_ANDROID, request.requestPair.platform)
        assertEquals("BBBBBBBBBBBBBBBBBBBBBB", request.requestPair.replacesDeviceId)
    }

    @Test
    fun aWrongCodeIsNotTaken() {
        assertEquals(PairingResult.CodeNotTaken, pair(clementine(paired(serverId)), key = RemoteKeys.pairingKey("x")))
    }

    @Test
    fun anotherClementineIsRefused() {
        assertEquals(PairingResult.OtherServer, pair(clementine(paired("someone-else"))))
    }

    @Test
    fun aRefusalIsReported() {
        val refused = Message.newBuilder()
            .setType(MsgType.DISCONNECT)
            .setResponseDisconnect(ResponseDisconnect.newBuilder().setReasonDisconnect(ReasonDisconnect.Pairing_Refused))
            .build()
        assertEquals(PairingResult.Refused, pair(clementine(refused)))
    }

    @Test
    fun nothingListeningCantConnect() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val result = PairingClient.pair(
            "127.0.0.1", port, Psk(RemoteKeys.PAIRING_IDENTITY, RemoteKeys.pairingKey(code)), "Pixel 9",
        )
        assertEquals(PairingResult.CantConnect, result)
    }

    // Re-keying.

    private val oldSecret = ByteArray(32) { 7 }
    private val overX25519 = Pairing(serverId, "AAAAAAAAAAAAAAAAAAAAAA", oldSecret, PskSocket.X25519)

    /** Answers REQUEST_PAIR over the device key of [oldSecret] with [reply], as Clementine re-keys. */
    private fun rekeyingClementine(reply: Message, groups: IntArray = intArrayOf(PskSocket.X25519MLKEM768, PskSocket.X25519)) =
        server(devices(oldSecret), groups) { input, out ->
            val request = ByteArray(input.readInt())
            input.readFully(request)
            requests += Message.parseFrom(request)
            val bytes = reply.toByteArray()
            out.writeInt(bytes.size)
            out.write(bytes)
            out.flush()
        }

    @Test
    fun rekeyingOverTheHybridGroupGivesANewSecret() {
        val server = rekeyingClementine(paired(serverId))
        val rekeyed = PairingClient.rekey("127.0.0.1", server.port, overX25519)!!
        assertEquals(serverId, rekeyed.serverId)
        assertEquals("AAAAAAAAAAAAAAAAAAAAAA", rekeyed.deviceId)
        assertArrayEquals(secret, rekeyed.secret)
        assertEquals(PskSocket.X25519MLKEM768, rekeyed.deliveredOverGroup)

        // Asked over the device key, not a pairing code.
        assertTrue(server.identities.poll(5, TimeUnit.SECONDS)!!.startsWith("d1:"))
        val request = requests.poll(5, TimeUnit.SECONDS)!!
        assertEquals(MsgType.REQUEST_PAIR, request.type)
        assertEquals(ClientPlatform.CLIENT_PLATFORM_ANDROID, request.requestPair.platform)
    }

    @Test
    fun rekeyingOverX25519AsksForNothing() {
        val server = rekeyingClementine(paired(serverId), intArrayOf(PskSocket.X25519))
        assertEquals(null, PairingClient.rekey("127.0.0.1", server.port, overX25519))
        assertEquals(null, requests.poll(500, TimeUnit.MILLISECONDS))
    }

    @Test
    fun aSecretForAnotherRecordIsNotTaken() {
        val other = Message.newBuilder()
            .setType(MsgType.PAIRED)
            .setResponsePaired(
                ResponsePaired.newBuilder()
                    .setDeviceId("BBBBBBBBBBBBBBBBBBBBBB")
                    .setDeviceSecret(ByteString.copyFrom(secret))
                    .setServerId(serverId),
            )
            .build()
        assertEquals(null, PairingClient.rekey("127.0.0.1", rekeyingClementine(other).port, overX25519))
        assertEquals(null, PairingClient.rekey("127.0.0.1", rekeyingClementine(paired("someone-else")).port, overX25519))
    }

    @Test
    fun aRefusedRekeyKeepsTheOldSecret() {
        val refused = Message.newBuilder()
            .setType(MsgType.DISCONNECT)
            .setResponseDisconnect(ResponseDisconnect.newBuilder().setReasonDisconnect(ReasonDisconnect.Pairing_Refused))
            .build()
        assertEquals(null, PairingClient.rekey("127.0.0.1", rekeyingClementine(refused).port, overX25519))
    }
}
