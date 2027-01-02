package de.qspool.clementineremote.ui.connect

import de.qspool.clementineremote.backend.pairing.RemoteKeys

/**
 * The Clementine that auto-connect looks for on the network when it isn't at its saved address.
 * One this phone is paired with ([serverId]) is known by the tag of its server id it publishes
 * (the Zeroconf `sid`), which stays the same when its address or name changes; one that
 * publishes no tag, or one this phone isn't paired with, by its network [name]. A server that
 * publishes another tag isn't it, whatever it's called. The tag is only a hint: connecting to a
 * paired Clementine goes inside TLS, and the handshake is what's trusted.
 *
 * With [notAt], a Clementine at that address isn't taken, as after the connection there was lost.
 */
class AutoConnectTarget(val name: String?, serverId: String?, private val notAt: Pair<String, Int>? = null) {

    private val tag = serverId?.let(RemoteKeys::zeroconfTag)

    /** Whether [server] is the Clementine looked for. */
    fun matches(server: Server): Boolean {
        if (notAt == server.host to server.port) return false
        if (tag != null && server.tag != null) return server.tag == tag
        return name != null && server.name == name
    }
}
