package de.qspool.clementineremote.backend.push

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.google.protobuf.ByteString
import de.qspool.clementineremote.backend.pairing.Base64Url
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.PushEncryptionAlgorithm
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.PushSignatureAlgorithm
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.WebPushSubscription
import org.json.JSONException
import org.json.JSONObject

/** Where a push service takes one Clementine's pushes to this phone, and the keys to encrypt them with. */
data class PushSubscription(
    val endpoint: String,
    /** The subscription's P-256 public key, in unpadded base64url. */
    val publicKey: String,
    /** Its authentication secret, in unpadded base64url. */
    val authSecret: String,
) {
    /** Whether pushes go to the service over https. Clementine sends them no other way. */
    val isSecure: Boolean get() = endpoint.startsWith("https://", ignoreCase = true)

    /** What Clementine is told, or null if it can't use this subscription, such as over plain http. */
    fun toProto(): WebPushSubscription? {
        if (!isSecure) return null
        val key = Base64Url.decode(publicKey) ?: return null
        val secret = Base64Url.decode(authSecret) ?: return null
        return WebPushSubscription.newBuilder()
            .setEndpoint(endpoint)
            .setEncryptionAlgorithm(PushEncryptionAlgorithm.PUSH_ENCRYPTION_ALGORITHM_P256_AES128GCM)
            .setPublicKey(ByteString.copyFrom(key))
            .setAuthSecret(ByteString.copyFrom(secret))
            .setSignatureAlgorithm(PushSignatureAlgorithm.PUSH_SIGNATURE_ALGORITHM_ES256)
            .build()
    }
}

/**
 * The subscription with a push service for each paired Clementine, by server id, and the
 * Clementine's signing key each was asked for with. In preferences of their own, which aren't
 * backed up: a subscription reaches this phone alone.
 */
class PushSubscriptions(private val preferences: SharedPreferences) {

    constructor(context: Context) : this(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    /** The signing key [serverId]'s subscription was asked for with, or null if none was. */
    fun signingKey(serverId: String): String? = preferences.getString(KEY_PREFIX + serverId, null)

    /** Notes that a subscription for [serverId] is asked for with [signingKey]. One made with another goes. */
    fun ask(serverId: String, signingKey: String) {
        if (signingKey(serverId) == signingKey) return
        preferences.edit {
            putString(KEY_PREFIX + serverId, signingKey)
            remove(SUBSCRIPTION_PREFIX + serverId)
        }
    }

    fun get(serverId: String): PushSubscription? {
        val json = preferences.getString(SUBSCRIPTION_PREFIX + serverId, null) ?: return null
        return try {
            val o = JSONObject(json)
            PushSubscription(o.getString("endpoint"), o.getString("public_key"), o.getString("auth_secret"))
        } catch (e: JSONException) {
            null
        }
    }

    fun put(serverId: String, subscription: PushSubscription) {
        val o = JSONObject()
            .put("endpoint", subscription.endpoint)
            .put("public_key", subscription.publicKey)
            .put("auth_secret", subscription.authSecret)
        preferences.edit { putString(SUBSCRIPTION_PREFIX + serverId, o.toString()) }
    }

    /** Drops the subscription for [serverId], but still expects one: another push service is to give it. */
    fun renew(serverId: String) = preferences.edit { remove(SUBSCRIPTION_PREFIX + serverId) }

    fun remove(serverId: String) {
        preferences.edit {
            remove(KEY_PREFIX + serverId)
            remove(SUBSCRIPTION_PREFIX + serverId)
        }
    }

    /** The server ids a subscription was asked for. */
    fun serverIds(): List<String> =
        preferences.all.keys.filter { it.startsWith(KEY_PREFIX) }.map { it.removePrefix(KEY_PREFIX) }

    /** Calls [listener] on each change, until it's taken away again. The caller has to keep hold of it. */
    fun addListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        preferences.registerOnSharedPreferenceChangeListener(listener)

    fun removeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        preferences.unregisterOnSharedPreferenceChangeListener(listener)

    companion object {
        private const val FILE = "push"
        private const val KEY_PREFIX = "signing_key:"
        private const val SUBSCRIPTION_PREFIX = "subscription:"
    }
}
