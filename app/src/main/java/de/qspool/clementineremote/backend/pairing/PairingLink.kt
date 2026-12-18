package de.qspool.clementineremote.backend.pairing

import java.net.URI
import java.net.URLDecoder

/**
 * What a pairing link from Clementine's QR code carries, as "Pairing codes" in Clementine's
 * docs/remote-protocol.md describes:
 *
 *     clementine-remote://pair?v=1&host=…&host=…&port=…&id=…&secret=…
 *
 * The parameters, not the scheme, are the link, so a later https link with the same query reads
 * the same way through [fromQuery].
 */
class PairingLink(
    /** Most likely first. A client tries them in order. */
    val hosts: List<String>,
    val port: Int,
    val serverId: String,
    val linkSecret: ByteArray,
) {
    companion object {
        const val SCHEME = "clementine-remote"
        const val HOST = "pair"

        /** Hosts beyond this many are ignored: Clementine sends at most four and a .local name. */
        const val MAX_HOSTS = 8

        /** The link in [uri], or null if it isn't a pairing link this app can use. */
        fun fromUri(uri: String): PairingLink? {
            val parsed = try {
                URI(uri)
            } catch (e: Exception) {
                return null
            }
            if (!SCHEME.equals(parsed.scheme, ignoreCase = true) || !HOST.equals(parsed.host, ignoreCase = true)) {
                return null
            }
            return fromQuery(parsed.rawQuery ?: return null)
        }

        /** The link in a query string, still percent-encoded. Unknown parameters are ignored. */
        fun fromQuery(rawQuery: String): PairingLink? {
            val params = mutableMapOf<String, MutableList<String>>()
            for (pair in rawQuery.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                val key = decode(if (eq < 0) pair else pair.substring(0, eq)) ?: return null
                val value = decode(if (eq < 0) "" else pair.substring(eq + 1)) ?: return null
                params.getOrPut(key) { mutableListOf() } += value
            }
            fun single(key: String) = params[key]?.singleOrNull()

            if (single("v") != "1") return null
            val hosts = params["host"].orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_HOSTS)
            if (hosts.isEmpty()) return null
            val port = single("port")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val serverId = single("id")?.takeIf { it.isNotEmpty() } ?: return null
            val secret = single("secret")?.let { Base64Url.decode(it) }
                ?.takeIf { it.size == RemoteKeys.KEY_SIZE } ?: return null
            return PairingLink(hosts, port, serverId, secret)
        }

        private fun decode(text: String): String? = try {
            // A literal "+" stays a "+": Clementine percent-encodes everything else.
            URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
