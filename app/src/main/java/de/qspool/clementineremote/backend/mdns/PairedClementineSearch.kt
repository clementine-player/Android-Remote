package de.qspool.clementineremote.backend.mdns

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import de.qspool.clementineremote.BuildConfig
import de.qspool.clementineremote.backend.pairing.PairedConnections
import de.qspool.clementineremote.backend.pairing.PairingStore
import de.qspool.clementineremote.backend.pairing.RemoteKeys
import de.qspool.clementineremote.utils.Utilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

/**
 * Looks on the local network, for a moment, for a paired Clementine that isn't at any address
 * this phone knows for it, as when its computer's address changed: for background work, which
 * has no connect screen looking. It's known by the tag of its server id that it publishes (the
 * Zeroconf `sid`). The tag is only a hint: connecting there goes inside TLS, and the handshake is
 * what's trusted.
 */
object PairedClementineSearch {

    private const val TAG = "PairedClementineSearch"

    /** How long to look for, by default. */
    const val TIMEOUT_MS = 3_000L

    /** A Clementine published on the network. */
    internal data class Published(val host: String, val port: Int, val tag: String?)

    /**
     * Where the Clementine [serverId] is published on the network now, looking for up to
     * [timeoutMs]; each address is noted as its own, so that connecting there goes inside TLS.
     * Nothing if this phone isn't paired with it.
     */
    suspend fun find(context: Context, serverId: String, timeoutMs: Long = TIMEOUT_MS): List<Pair<String, Int>> {
        if (!BuildConfig.TESTING_FEATURES || PairingStore(context).get(serverId) == null) return emptyList()
        val tag = RemoteKeys.zeroconfTag(serverId)
        val found = withTag(browse(context, timeoutMs), tag)
        for ((host, port) in found) PairedConnections.foundOnNetwork(context, tag, host, port)
        Log.i(TAG, if (found.isEmpty()) "Not on the network" else "Found on the network")
        return found
    }

    /** The addresses of those of [published] that publish [tag], each once. */
    internal fun withTag(published: List<Published>, tag: String): List<Pair<String, Int>> =
        published.filter { it.tag == tag }.map { it.host to it.port }.distinct()

    /** The Clementines published on each local network, looking for up to [timeoutMs]. */
    private suspend fun browse(context: Context, timeoutMs: Long): List<Published> = withContext(Dispatchers.IO) {
        val addresses = Utilities.getLocalNetworkAddresses(context)
        if (addresses.isEmpty()) return@withContext emptyList()
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("Clementine search")?.apply {
            setReferenceCounted(false)
            acquire()
        }
        try {
            coroutineScope {
                addresses.map { address ->
                    async {
                        try {
                            JmDNS.create(address).use { jmdns ->
                                jmdns.list(ClementineMDnsDiscovery.SERVICE_TYPE, timeoutMs).mapNotNull(::published)
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Couldn't look on the network", e)
                            emptyList()
                        }
                    }
                }.awaitAll().flatten()
            }
        } finally {
            if (lock?.isHeld == true) lock.release()
        }
    }

    private fun published(info: ServiceInfo): Published? {
        val host = ClementineMDnsDiscovery.hostOf(info) ?: return null
        return Published(host, info.port, info.getPropertyString(ClementineMDnsDiscovery.SERVER_ID_TAG))
    }
}
