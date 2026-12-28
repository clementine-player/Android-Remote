package de.qspool.clementineremote.backend.pairing

import android.content.Context
import de.qspool.clementineremote.BuildConfig
import org.bouncycastle.tls.TlsException
import java.io.IOException
import java.net.Socket
import java.util.Collections
import kotlin.concurrent.thread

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
     * The key to connect with to the paired Clementine that calls itself [serverId], wherever it
     * is, with a new identity each time; null if this phone isn't paired with it.
     */
    fun pskFor(context: Context?, serverId: String): Psk? {
        if (!BuildConfig.TESTING_FEATURES || context == null) return null
        return PairingStore(context).get(serverId)?.newPsk()
    }

    // Server ids being re-keyed now, so that reconnecting doesn't start a second one.
    private val rekeying = Collections.synchronizedSet(HashSet<String>())

    /**
     * Called once [socket] has connected to [host] and [port]. If it reached a paired Clementine
     * over a stronger key exchange group than this phone's secret for it came over, asks for a new secret in the background, on a connection of its own, so that the one just
     * made carries on undisturbed.
     */
    @JvmStatic
    fun connected(context: Context?, socket: Socket, host: String, port: Int) {
        if (!BuildConfig.TESTING_FEATURES || context == null || socket !is PskSocket) return
        val store = PairingStore(context)
        val pairing = store.pairingAt(host, port) ?: return
        socket.usedKey?.let { store.connectedWithKey(pairing.serverId, it) }
        if (!pairing.shouldRekeyOver(socket.negotiatedGroup)) return
        if (!rekeying.add(pairing.serverId)) return
        thread(name = "Rekey", isDaemon = true) {
            try {
                rekey(store, host, port, pairing)
            } finally {
                rekeying.remove(pairing.serverId)
            }
        }
    }

    /** Re-keys [pairing] with the Clementine at [host] and [port]; whether a new secret was stored. */
    internal fun rekey(store: PairingStore, host: String, port: Int, pairing: Pairing): Boolean {
        val rekeyed = PairingClient.rekey(host, port, pairing) ?: return false
        return store.putRekeyed(rekeyed, pairing)
    }

    /**
     * Whether a Clementine that answered in the clear at [host] and [port], calling itself
     * [serverId], is one this phone is paired with, as when its address changed. If so, the
     * address is noted as its own, and the caller drops the connection and connects again, which
     * then goes inside TLS: a paired Clementine is never used in the clear. Whatever answered
     * has to prove it holds the phone's secret there, so claiming another's server id gains
     * nothing.
     */
    @JvmStatic
    fun pairedButInTheClear(context: Context?, serverId: String, host: String, port: Int): Boolean {
        if (!BuildConfig.TESTING_FEATURES || context == null || serverId.isEmpty()) return false
        val store = PairingStore(context)
        if (store.get(serverId) == null) return false
        store.rememberAddress(serverId, host, port)
        return true
    }

    /**
     * Notes that a Clementine found on the network at [host] and [port] publishes [tag] as its
     * Zeroconf `sid`, so that if it's one this phone is paired with, connecting there goes
     * inside TLS from the start. The tag is only a hint: the handshake is what's trusted.
     */
    @JvmStatic
    fun foundOnNetwork(context: Context?, tag: String?, host: String, port: Int) {
        if (!BuildConfig.TESTING_FEATURES || context == null || tag.isNullOrEmpty()) return
        val store = PairingStore(context)
        val serverId = store.serverIds().firstOrNull { RemoteKeys.zeroconfTag(it) == tag } ?: return
        if (store.serverIdAt(host, port) != serverId) store.rememberAddress(serverId, host, port)
    }

    /**
     * Whether connecting failed in the TLS handshake, as when whatever answered couldn't prove it
     * holds this phone's secret, rather than because nothing answered or the connection dropped.
     */
    @JvmStatic
    fun isHandshakeFailure(e: IOException): Boolean = e is TlsException
}
