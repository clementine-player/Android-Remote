package de.qspool.clementineremote.backend.pairing

import org.bouncycastle.tls.BasicTlsPSKExternal
import org.bouncycastle.tls.CipherSuite
import org.bouncycastle.tls.DefaultTlsClient
import org.bouncycastle.tls.PRFAlgorithm
import org.bouncycastle.tls.ProtocolVersion
import org.bouncycastle.tls.ServerOnlyTlsAuthentication
import org.bouncycastle.tls.TlsAuthentication
import org.bouncycastle.tls.TlsClientContext
import org.bouncycastle.tls.TlsClientProtocol
import org.bouncycastle.tls.TlsServerCertificate
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.security.SecureRandom
import java.util.Vector
import javax.net.SocketFactory

/** A PSK identity and its key, for one connection. */
class Psk(val identity: String, val key: ByteArray)

/**
 * A socket that makes a TLS 1.3 handshake with a pre-shared key as soon as it connects, and then
 * reads and writes the plaintext inside it, as "TLS parameters" in Clementine's
 * docs/remote-protocol.md describes. Android's own TLS can't use an external PSK in TLS 1.3, so this
 * is Bouncy Castle's.
 *
 * Because it's a plain [Socket] to its users, the remote protocol, OkHttp and ExoPlayer can all run
 * over it unchanged.
 */
class PskSocket(private val psk: () -> Psk) : Socket() {

    private var protocol: TlsClientProtocol? = null

    /** The key exchange group the handshake used, such as [X25519MLKEM768], or 0 before it. */
    @Volatile
    var negotiatedGroup = 0
        private set

    /** The key the handshake used, or null before it. */
    @Volatile
    var usedKey: ByteArray? = null
        private set

    override fun connect(endpoint: SocketAddress, timeout: Int) {
        super.connect(endpoint, timeout)
        val previousTimeout = soTimeout
        // The handshake gets the same time as connecting did.
        if (timeout > 0) soTimeout = timeout
        try {
            handshake(psk())
        } catch (e: IOException) {
            super.close()
            throw e
        }
        soTimeout = previousTimeout
    }

    private fun handshake(psk: Psk) {
        val crypto = BcTlsCrypto(SecureRandom())
        var context: TlsClientContext? = null
        val client = object : DefaultTlsClient(crypto) {
            override fun init(clientContext: TlsClientContext) {
                super.init(clientContext)
                context = clientContext
            }

            override fun getSupportedVersions(): Array<ProtocolVersion> = ProtocolVersion.TLSv13.only()

            override fun getSupportedCipherSuites(): IntArray = CIPHER_SUITES

            override fun getSupportedGroups(namedGroupRoles: Vector<*>?): Vector<Int> = Vector(GROUPS)

            // Both shares up front, so a Clementine without the hybrid group needs no second round trip.
            override fun getEarlyKeyShareGroups(): Vector<Int> = Vector(GROUPS)

            override fun getExternalPSKs(): Vector<Any> = Vector(
                listOf(
                    BasicTlsPSKExternal(
                        psk.identity.toByteArray(Charsets.US_ASCII),
                        crypto.createSecret(psk.key),
                        PRFAlgorithm.tls13_hkdf_sha256,
                    ),
                ),
            )

            override fun getAuthentication(): TlsAuthentication = object : ServerOnlyTlsAuthentication() {
                override fun notifyServerCertificate(serverCertificate: TlsServerCertificate) {
                    // Clementine never sends a certificate: one that does didn't take our key.
                    throw IOException("The server sent a certificate instead of using the pre-shared key")
                }
            }
        }
        val tls = TlsClientProtocol(super.getInputStream(), super.getOutputStream())
        tls.connect(client)
        negotiatedGroup = context?.securityParametersConnection?.negotiatedGroup ?: 0
        usedKey = psk.key
        protocol = tls
    }

    override fun getInputStream(): InputStream = protocol?.inputStream ?: throw IOException("Not connected")

    override fun getOutputStream(): OutputStream = protocol?.outputStream ?: throw IOException("Not connected")

    @Synchronized
    override fun close() {
        try {
            protocol?.close()
        } catch (e: IOException) {
            // Closing anyway.
        } finally {
            super.close()
        }
    }

    // TLS can't half-close. OkHttp only uses these to abandon a connection, which close() does.
    override fun shutdownInput() {}

    override fun shutdownOutput() {}

    companion object {
        /** Hybrid ML-KEM-768 and X25519 (draft-ietf-tls-ecdhe-mlkem). */
        const val X25519MLKEM768 = 0x11EC

        /** Plain X25519, for a Clementine on OpenSSL before 3.5. */
        const val X25519 = 29

        /**
         * The key exchange groups this phone offers, strongest first. A secret delivered over one
         * is replaced as soon as a connection uses one before it (see [Pairing.shouldRekeyOver]),
         * so a stronger group added at the front retires secrets from the weaker ones by itself.
         */
        val GROUPS = listOf(X25519MLKEM768, X25519)

        /**
         * Where [group] is in [GROUPS], 0 for the strongest, or null for none or for one this
         * phone doesn't offer.
         */
        fun rank(group: Int): Int? = GROUPS.indexOf(group).takeIf { it >= 0 }

        /**
         * One suite, as Clementine's: it hashes with SHA-256, as every key is used with, and is
         * quicker than AES-GCM in Bouncy Castle's Java code.
         */
        private val CIPHER_SUITES = intArrayOf(CipherSuite.TLS_CHACHA20_POLY1305_SHA256)
    }
}

/** Makes [PskSocket]s, each asking [psk] for its identity and key as it connects. */
class PskSocketFactory(private val psk: () -> Psk) : SocketFactory() {
    override fun createSocket(): Socket = PskSocket(psk)

    override fun createSocket(host: String, port: Int): Socket =
        PskSocket(psk).apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        createSocket(host, port)

    override fun createSocket(host: InetAddress, port: Int): Socket =
        PskSocket(psk).apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        createSocket(address, port)
}
