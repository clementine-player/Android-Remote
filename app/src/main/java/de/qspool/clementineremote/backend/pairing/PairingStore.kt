package de.qspool.clementineremote.backend.pairing

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.util.Locale

/** What a phone holds for one Clementine it has paired with. */
class Pairing(
    val serverId: String,
    /** Names this phone's record in that Clementine. */
    val deviceId: String,
    /** The device secret its keys are derived from. */
    val secret: ByteArray,
    /** The key exchange group the secret came over, such as [PskSocket.X25519MLKEM768]. */
    val deliveredOverGroup: Int,
) {
    /**
     * Whether a connection that negotiated [group] should ask for a new secret: one delivered
     * over a weaker group, as ranked by [PskSocket.GROUPS], could be recovered later from a
     * recording of the pairing if that group is broken, and the stronger one now in use protects
     * a new one. A secret stored before its group was noted counts as the weakest.
     */
    fun shouldRekeyOver(group: Int): Boolean {
        val rank = PskSocket.rank(group) ?: return false
        val deliveredRank = PskSocket.rank(deliveredOverGroup) ?: return true
        return rank < deliveredRank
    }

    /** The PSK for a new connection, with an identity of its own. */
    fun newPsk(): Psk = Psk(RemoteKeys.newDeviceIdentity(secret), RemoteKeys.devicePsk(secret))
}

/**
 * The device secrets this phone holds, one per server id, and the servers it has seen offer
 * encryption. Kept in preferences of their own, which Android's backup includes, so that a new
 * phone restored from a backup just works: see "Rules for clients" in Clementine's
 * docs/remote-protocol.md. Never cleared because a handshake failed.
 */
class PairingStore(private val preferences: SharedPreferences) {

    constructor(context: Context) : this(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    fun get(serverId: String): Pairing? {
        val json = preferences.getString(PAIRED_PREFIX + serverId, null) ?: return null
        return try {
            val o = JSONObject(json)
            val secret = Base64Url.decode(o.getString("secret"))?.takeIf { it.size == RemoteKeys.KEY_SIZE }
                ?: return null
            Pairing(serverId, o.getString("device_id"), secret, o.optInt("group"))
        } catch (e: org.json.JSONException) {
            null
        }
    }

    /** Stores [pairing], replacing what this phone held for its server id. */
    fun put(pairing: Pairing) {
        val o = JSONObject()
            .put("device_id", pairing.deviceId)
            .put("secret", Base64Url.encode(pairing.secret))
            .put("group", pairing.deliveredOverGroup)
        // commit, not apply: nothing else may happen before the secret is safe.
        preferences.edit()
            .putString(PAIRED_PREFIX + pairing.serverId, o.toString())
            .putBoolean(SEEN_TLS_PREFIX + pairing.serverId, true)
            .commit()
    }

    /**
     * Stores [rekeyed], a new secret for a pairing this phone holds, unless what it holds for that
     * server id changed meanwhile, as when it paired again. Returns whether it was stored.
     */
    fun putRekeyed(rekeyed: Pairing, old: Pairing): Boolean = synchronized(LOCK) {
        val held = get(old.serverId) ?: return false
        if (held.deviceId != old.deviceId || !held.secret.contentEquals(old.secret)) return false
        put(rekeyed)
        true
    }

    /** Forgets the secret for [serverId], as when that Clementine says this phone was removed. */
    fun forget(serverId: String) {
        preferences.edit().remove(PAIRED_PREFIX + serverId).commit()
    }

    /** Notes that [serverId] offered encryption, after which this phone never uses the clear with it. */
    fun markOffersTls(serverId: String) {
        if (!offersTls(serverId)) preferences.edit().putBoolean(SEEN_TLS_PREFIX + serverId, true).apply()
    }

    fun offersTls(serverId: String): Boolean = preferences.getBoolean(SEEN_TLS_PREFIX + serverId, false)

    /**
     * Notes that [serverId] answered at [host] and [port], as after pairing there, so that a
     * connection to that address knows which secret to prove.
     */
    fun rememberAddress(serverId: String, host: String, port: Int) {
        preferences.edit().putString(addressKey(host, port), serverId).apply()
    }

    /** The server id last seen at [host] and [port], if any. */
    fun serverIdAt(host: String, port: Int): String? = preferences.getString(addressKey(host, port), null)

    /** The pairing for the Clementine last seen at [host] and [port], if this phone holds one. */
    fun pairingAt(host: String, port: Int): Pairing? = serverIdAt(host, port)?.let(::get)

    /** The server ids this phone holds a secret for. */
    fun serverIds(): List<String> =
        preferences.all.keys.filter { it.startsWith(PAIRED_PREFIX) }.map { it.removePrefix(PAIRED_PREFIX) }

    companion object {
        /** The preferences file, which the backup rules name. */
        const val FILE = "pairing"
        private const val PAIRED_PREFIX = "paired:"
        private const val SEEN_TLS_PREFIX = "offers_tls:"
        private const val ADDRESS_PREFIX = "address:"

        // Every store reads and writes the same file.
        private val LOCK = Any()

        // Host names are case-insensitive; an IPv6 address has colons, so the port goes first.
        private fun addressKey(host: String, port: Int) =
            "$ADDRESS_PREFIX$port/${host.trim().lowercase(Locale.ROOT)}"
    }
}
