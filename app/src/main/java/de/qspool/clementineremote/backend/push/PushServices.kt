package de.qspool.clementineremote.backend.push

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import de.qspool.clementineremote.App
import de.qspool.clementineremote.SharedPreferencesKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.ResolvedDistributor

/** Something that can deliver Clementine's pushes to this phone: a UnifiedPush app, or Google's service. */
data class PushServiceChoice(val packageName: String, val name: String)

/** The push services on the phone, for the settings. */
data class PushServiceState(
    val choices: List<PushServiceChoice>,
    /** The package name of the one that's used, or null if there's none. */
    val current: String?,
    /** Whether it gave the phone an address over plain http, where Clementine doesn't send pushes. */
    val insecure: Boolean,
) {
    /** Whether there's something to choose or to know. */
    val worthShowing: Boolean get() = current != null && (choices.size > 1 || insecure)
}

/** Which of the push services on the phone delivers Clementine's pushes. Not for the main thread. */
object PushServices {

    /**
     * The package name of the push service to use: the one chosen in the settings, or until then the
     * one in use, the phone's default for UnifiedPush, or the first by name. An app the user
     * installed for it goes before Google's service, which is inside this app.
     */
    fun current(context: Context): String? {
        val default = UnifiedPush.resolveDefaultDistributor(context) as? ResolvedDistributor.Found
        return choose(
            available = UnifiedPush.getDistributors(context),
            chosen = App.getPreferences().getString(SharedPreferencesKeys.SP_PUSH_SERVICE, null),
            inUse = UnifiedPush.getSavedDistributor(context),
            default = default?.packageName,
            own = context.packageName,
        )
    }

    internal fun choose(
        available: List<String>, chosen: String?, inUse: String?, default: String?, own: String,
    ): String? =
        listOf(chosen, inUse, default).firstOrNull { it != null && it in available }
            ?: available.filter { it != own }.minOrNull()
            ?: available.firstOrNull()

    /** The push services now, and again whenever what's chosen or subscribed to changes. */
    fun states(context: Context): Flow<PushServiceState> = callbackFlow {
        val subscriptions = PushSubscriptions(context)
        val preferences = App.getPreferences()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
        subscriptions.addListener(listener)
        preferences.registerOnSharedPreferenceChangeListener(listener)
        trySend(Unit)
        awaitClose {
            subscriptions.removeListener(listener)
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }.conflate().map { state(context) }.flowOn(Dispatchers.IO)

    private fun state(context: Context): PushServiceState {
        val subscriptions = PushSubscriptions(context)
        return PushServiceState(
            choices = UnifiedPush.getDistributors(context)
                .map { PushServiceChoice(it, name(context, it)) }
                .sortedBy { it.name.lowercase() },
            current = current(context),
            insecure = subscriptions.serverIds().any { subscriptions.get(it)?.isSecure == false },
        )
    }

    private fun name(context: Context, packageName: String): String {
        if (packageName == context.packageName) return GOOGLE
        val packages = context.packageManager
        return try {
            packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            packageName
        }
    }

    /** Whose service delivers the pushes that come through this app itself. */
    private const val GOOGLE = "Google"
}
