package de.qspool.clementineremote.backend.push

import android.content.Context
import android.util.Log
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.ResolvedDistributor

/**
 * Subscribes through UnifiedPush: an app on the phone that delivers pushes (a distributor), such as
 * ntfy, that the user has chosen for it, or on Google Play builds, Google's own service if there's
 * none. With neither, there are no pushes, and Clementine's changes wait for the phone to connect.
 */
class UnifiedPushProvider(private val context: Context) : PushProvider {

    override fun subscribe(serverId: String, signingKey: String) {
        if (UnifiedPush.getSavedDistributor(context) == null) {
            UnifiedPush.saveDistributor(context, distributor() ?: return)
        }
        try {
            UnifiedPush.register(context, instance = serverId, vapid = signingKey)
        } catch (e: UnifiedPush.VapidNotValidException) {
            Log.w(TAG, "The push service can't use Clementine's key", e)
        }
    }

    override fun unsubscribe(serverId: String) = UnifiedPush.unregister(context, instance = serverId)

    /**
     * The distributor to use, without asking: the user's default, or with several and no default,
     * the first by name. An app the user installed for it goes before the one inside this app.
     */
    private fun distributor(): String? {
        val default = UnifiedPush.resolveDefaultDistributor(context)
        if (default is ResolvedDistributor.Found) return default.packageName
        val all = UnifiedPush.getDistributors(context)
        return all.filter { it != context.packageName }.minOrNull() ?: all.firstOrNull()
    }

    private companion object {
        const val TAG = "UnifiedPushProvider"
    }
}
