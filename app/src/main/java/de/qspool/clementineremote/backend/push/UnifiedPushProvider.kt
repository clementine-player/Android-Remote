package de.qspool.clementineremote.backend.push

import android.content.Context
import android.util.Log
import org.unifiedpush.android.connector.UnifiedPush

/**
 * Subscribes through UnifiedPush: an app on the phone that delivers pushes (a distributor), such as
 * ntfy, or on Google Play builds, Google's own service. [PushServices] says which. With neither,
 * there are no pushes, and Clementine's changes wait for the phone to connect.
 */
class UnifiedPushProvider(private val context: Context) : PushProvider {

    override fun subscribe(serverId: String, signingKey: String) {
        val service = PushServices.current(context) ?: return
        // Ends the subscriptions with the one before.
        if (service != UnifiedPush.getSavedDistributor(context)) UnifiedPush.saveDistributor(context, service)
        try {
            UnifiedPush.register(context, instance = serverId, vapid = signingKey)
        } catch (e: UnifiedPush.VapidNotValidException) {
            Log.w(TAG, "The push service can't use Clementine's key", e)
        }
    }

    override fun unsubscribe(serverId: String) = UnifiedPush.unregister(context, instance = serverId)

    private companion object {
        const val TAG = "UnifiedPushProvider"
    }
}
