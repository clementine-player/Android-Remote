package de.qspool.clementineremote.backend.pairing

import android.content.Context
import de.qspool.clementineremote.BuildConfig
import org.bouncycastle.tls.TlsException
import java.io.IOException
import java.net.Socket

/**
 * Picks how to reach Clementine at an address: inside TLS, proving this phone's device secret, if
 * it paired with the Clementine last seen there, and in the clear otherwise. A paired Clementine is
 * never reached in the clear, as "Rules for clients" in Clementine's docs/remote-protocol.md asks.
 * Only with testing features, until pairing is released.
 */
object PairedConnections {

    /** A socket to connect to [host] and [port] with; null [context] means no pairings to look in. */
    @JvmStatic
    fun socketFor(context: Context?, host: String, port: Int): Socket {
        if (!BuildConfig.TESTING_FEATURES || context == null) return Socket()
        val pairing = PairingStore(context).pairingAt(host, port) ?: return Socket()
        // A new identity each time the socket connects, so connections can't be linked.
        return PskSocket { pairing.newPsk() }
    }

    /**
     * Whether connecting failed in the TLS handshake, as when whatever answered couldn't prove it
     * holds this phone's secret, rather than because nothing answered or the connection dropped.
     */
    @JvmStatic
    fun isHandshakeFailure(e: IOException): Boolean = e is TlsException
}
