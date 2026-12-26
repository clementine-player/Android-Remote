package de.qspool.clementineremote.backend.push

import android.util.Log
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/** Hears from UnifiedPush. Each subscription's instance is the server id of the Clementine it's for. */
class UnifiedPushService : PushService() {

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        val keys = endpoint.pubKeySet ?: return
        Pushes.subscribed(applicationContext, instance, PushSubscription(endpoint.url, keys.pubKey, keys.auth))
    }

    override fun onMessage(message: PushMessage, instance: String) =
        Pushes.pushed(applicationContext, message.content)

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        // Asked for again on the next connection.
        Log.i(TAG, "Couldn't subscribe to pushes: $reason")
    }

    override fun onUnregistered(instance: String) = Pushes.unsubscribed(applicationContext, instance)

    private companion object {
        const val TAG = "UnifiedPushService"
    }
}
