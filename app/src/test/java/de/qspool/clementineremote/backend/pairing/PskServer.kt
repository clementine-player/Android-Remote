package de.qspool.clementineremote.backend.pairing

import org.bouncycastle.tls.BasicTlsPSKExternal
import org.bouncycastle.tls.CipherSuite
import org.bouncycastle.tls.DefaultTlsServer
import org.bouncycastle.tls.PRFAlgorithm
import org.bouncycastle.tls.ProtocolVersion
import org.bouncycastle.tls.PskIdentity
import org.bouncycastle.tls.TlsPSKExternal
import org.bouncycastle.tls.TlsServerProtocol
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.Vector
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** A server taking [keys] by identity, whose connections [session] handles once encrypted. */
class PskServer(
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
