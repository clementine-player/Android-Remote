package de.qspool.clementineremote.backend.push

import android.annotation.SuppressLint
import android.content.Context
import de.qspool.clementineremote.App
import de.qspool.clementineremote.BuildConfig
import de.qspool.clementineremote.backend.pairing.PairingStore
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseClementineInfo
import de.qspool.clementineremote.backend.sync.BackgroundSync
import de.qspool.clementineremote.backend.sync.PushWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Pushes from Clementine, which wake the phone to take the changes made in its Devices tab to
 * what's kept here ([PushWorker]). Everything runs in order, off the main thread. Only with testing
 * features, as syncing.
 */
object Pushes {

    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    // Holds the application's context only.
    @SuppressLint("StaticFieldLeak")
    private var registrar: PushRegistrar? = null

    /** Runs [action] with the registrar, after everything asked for before. */
    private fun withRegistrar(context: Context, action: PushRegistrar.() -> Unit) {
        if (!BuildConfig.TESTING_FEATURES) return
        val app = context.applicationContext
        scope.launch {
            val current = registrar ?: PushRegistrar(
                PushSubscriptions(app), PairingStore(app), UnifiedPushProvider(app),
                enabled = { BackgroundSync.enabled(App.getPreferences()) },
            ).also { registrar = it }
            current.action()
        }
    }

    /** See [PushRegistrar.connected]. */
    fun connected(context: Context, info: ResponseClementineInfo, send: (ClementineMessage) -> Unit) =
        withRegistrar(context) { connected(info, send) }

    /** See [PushRegistrar.register]. */
    fun register(context: Context, info: ResponseClementineInfo, send: (ClementineMessage) -> Unit) =
        withRegistrar(context) { register(info, send) }

    fun subscribed(context: Context, serverId: String, subscription: PushSubscription) =
        withRegistrar(context) { subscribed(serverId, subscription) }

    fun unsubscribed(context: Context, serverId: String) = withRegistrar(context) { unsubscribed(serverId) }

    /** Update kept music in the background was turned on or off. */
    fun settingChanged(context: Context) = withRegistrar(context) { settingChanged() }

    /** Another push service was chosen in the settings. */
    fun serviceChanged(context: Context) = withRegistrar(context) { serviceChanged() }

    /** The phone is no longer paired with [serverId]. */
    fun forget(context: Context, serverId: String) = withRegistrar(context) { forget(serverId) }

    /** A push arrived, carrying [sealed]. */
    fun pushed(context: Context, sealed: ByteArray) {
        if (!BuildConfig.TESTING_FEATURES || !BackgroundSync.enabled(App.getPreferences())) return
        scope.launch {
            PushNudges.take(sealed, PairingStore(context))?.let { PushWorker.start(context, it) }
        }
    }
}
