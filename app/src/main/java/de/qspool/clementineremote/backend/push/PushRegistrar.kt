package de.qspool.clementineremote.backend.push

import android.content.Context
import android.util.Log
import de.qspool.clementineremote.backend.pairing.Base64Url
import de.qspool.clementineremote.backend.pairing.PairingStore
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.PushService
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.PushSignatureAlgorithm
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.PushSigningKey
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestReportPushRegistration
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseClementineInfo
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ServerFeature

/** The app's side of a Web Push service: UnifiedPush's in the app ([UnifiedPushService]). */
interface PushProvider {
    /**
     * Asks for a subscription for the pushes of the Clementine [serverId], which signs them with
     * [signingKey] (a P-256 public key in unpadded base64url). It arrives later, at
     * [PushRegistrar.subscribed]. Asking again for the same one is fine, and keeps it alive.
     */
    fun subscribe(serverId: String, signingKey: String)

    /** Ends the subscription for [serverId], if there is one. */
    fun unsubscribe(serverId: String)
}

/**
 * Tells each Clementine this phone is paired with where to push to it, so that it can wake the phone
 * for changes made in its Devices tab: each time the phone connects, and when that changes. Each
 * Clementine gets a subscription of its own, for its own signing key, so a push service can't tell
 * that they belong together. With [enabled] false, as with Update kept music in the background off,
 * it says to stop.
 *
 * It reads and writes preferences and databases, so nothing here is called on the main thread;
 * [Pushes] sees to that, and to calling it from one thread at a time.
 */
class PushRegistrar(
    private val subscriptions: PushSubscriptions,
    private val pairings: PairingStore,
    private val provider: PushProvider,
    private val enabled: () -> Boolean,
) {
    /** The app's connection, for changes while it's up: the INFO it began with, and how to send on it. */
    private class Connected(val info: ResponseClementineInfo, val send: (ClementineMessage) -> Unit)

    private var connected: Connected? = null

    /**
     * Clementine said what it is, in [info], on a connection inside TLS; [send] sends on it. It
     * keeps being told of changes there until the next one.
     */
    fun connected(info: ResponseClementineInfo, send: (ClementineMessage) -> Unit) {
        connected = Connected(info, send)
        register(info, send)
    }

    /** As [connected], for a connection that's soon over, such as a background sync's. */
    fun register(info: ResponseClementineInfo, send: (ClementineMessage) -> Unit) {
        if (info.serverId.isEmpty() || ServerFeature.SERVER_FEATURE_PUSH !in info.featuresList) return
        if (!enabled()) {
            forget(info.serverId)
            send(registration(info.serverId, null))
            return
        }
        // The first that this phone knows: Clementine lists the best first.
        val key = info.pushSigningKeysList.firstNotNullOfOrNull(::usableKey) ?: return
        val lastKey = subscriptions.signingKey(info.serverId)
        if (lastKey != key) {
            // A subscription only takes pushes signed with the key it was made for.
            if (lastKey != null) provider.unsubscribe(info.serverId)
            subscriptions.ask(info.serverId, key)
        }
        // Until there's one, Clementine keeps what the phone last said.
        subscriptions.get(info.serverId)?.let { send(registration(info.serverId, it)) }
        provider.subscribe(info.serverId, key)
    }

    /** The push service gave the phone [subscription] for the pushes of [serverId]. */
    fun subscribed(serverId: String, subscription: PushSubscription) {
        // Turned off, or forgotten, since it was asked for.
        if (subscriptions.signingKey(serverId) == null) {
            provider.unsubscribe(serverId)
            return
        }
        if (subscriptions.get(serverId) == subscription) return
        if (subscription.toProto() == null) {
            // Settings says so too, for one that's over plain http.
            Log.w(TAG, "The push service gave an endpoint Clementine can't use")
        }
        subscriptions.put(serverId, subscription)
        tell(serverId, subscription)
    }

    /** The push service ended the subscription for [serverId]. The next connection asks for another. */
    fun unsubscribed(serverId: String) {
        if (subscriptions.signingKey(serverId) == null) return
        subscriptions.remove(serverId)
        tell(serverId, null)
    }

    /** What [enabled] says changed. */
    fun settingChanged() {
        if (!enabled()) subscriptions.serverIds().forEach(::forget)
        connected?.let { register(it.info, it.send) }
    }

    /** Another push service was chosen: every subscription is asked for again, from that one. */
    fun serviceChanged() {
        if (!enabled()) return
        for (serverId in subscriptions.serverIds()) {
            val key = subscriptions.signingKey(serverId) ?: continue
            subscriptions.renew(serverId)
            provider.subscribe(serverId, key)
        }
    }

    /** Takes no more pushes from [serverId], as when the phone is no longer paired with it. */
    fun forget(serverId: String) {
        if (subscriptions.signingKey(serverId) == null) return
        subscriptions.remove(serverId)
        provider.unsubscribe(serverId)
    }

    private fun tell(serverId: String, subscription: PushSubscription?) {
        connected?.takeIf { it.info.serverId == serverId }?.send?.invoke(registration(serverId, subscription))
    }

    private fun registration(serverId: String, subscription: PushSubscription?): ClementineMessage {
        val registration = RequestReportPushRegistration.newBuilder()
        subscription?.toProto()?.let {
            registration.setService(PushService.PUSH_SERVICE_WEB_PUSH).setWebPush(it)
        }
        pairings.lastPushCount(serverId).takeIf { it > 0 }?.let(registration::setLastCount)
        return ClementineMessage(
            ClementineMessage.getMessageBuilder(MsgType.REPORT_PUSH_REGISTRATION)
                .setRequestReportPushRegistration(registration)
        )
    }

    private fun usableKey(key: PushSigningKey): String? =
        key.takeIf {
            it.algorithm == PushSignatureAlgorithm.PUSH_SIGNATURE_ALGORITHM_ES256 && it.publicKey.size() == P256_POINT_SIZE
        }?.let { Base64Url.encode(it.publicKey.toByteArray()) }

    private companion object {
        const val TAG = "PushRegistrar"

        /** An uncompressed point on P-256. */
        const val P256_POINT_SIZE = 65
    }
}
