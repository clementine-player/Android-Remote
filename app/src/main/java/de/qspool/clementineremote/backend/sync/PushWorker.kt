package de.qspool.clementineremote.backend.sync

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import de.qspool.clementineremote.App
import de.qspool.clementineremote.backend.RemoteRepository
import de.qspool.clementineremote.backend.downloader.DownloadNetwork
import de.qspool.clementineremote.backend.mdns.PairedClementineSearch
import de.qspool.clementineremote.backend.pairing.PairingStore
import de.qspool.clementineremote.backend.push.Pushes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Runs for a push from Clementine: connects to the Clementine that sent it, wherever it last
 * answered, or else wherever it's found on the network now, takes the changes to what's kept that
 * are waiting there, answers them, and then syncs if Download over allows the network. If
 * Clementine isn't reachable, as away from home, it pushes again later.
 */
class PushWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {

    // Before Android 12, urgent work runs as a foreground service, which shows this.
    override suspend fun getForegroundInfo(): ForegroundInfo =
        ForegroundInfo(SyncNotification.NOTIFICATION_ID, SyncNotification.gettingChanges(applicationContext))

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        inputData.getString(SERVER_ID)?.let { wake(it) }
        Result.success()
    }

    private suspend fun wake(serverId: String) {
        val preferences = App.getPreferences()
        if (!BackgroundSync.enabled(preferences)) return
        // Connected to it already, the app takes the changes as they're made.
        if (App.ClementineConnection?.isConnected == true && RemoteRepository.syncing.value.serverId == serverId) return

        // Google's push service may stop treating the app's pushes as urgent if they often don't lead
        // to a notification.
        SyncNotification.showGettingChanges(applicationContext)
        try {
            val connection = connect(serverId) ?: return
            connection.use {
                if (it.isEncrypted) Pushes.register(applicationContext, it.info, it::send)
                // A sync that's running doesn't take the changes that wait here, so this one follows it.
                do {
                    Syncer.awaitIdle()
                    val ran = Syncer.syncInBackground(
                        it.syncConnection(),
                        waitForEditsMs = EDITS_TIMEOUT_MS,
                        downloads = DownloadNetwork.chosen(preferences).allowsCurrentNetwork(applicationContext),
                        stopped = { isStopped },
                    )
                } while (!ran && !isStopped)
            }
        } finally {
            SyncNotification.hide(applicationContext)
        }
    }

    private suspend fun connect(serverId: String): BackgroundConnection? {
        val last = BackgroundSync.lastClementine(App.getPreferences())
        val known = addressesToTry(
            PairingStore(applicationContext).addressesOf(serverId), last?.let { it.host to it.port })
        val authCode = last?.authCode ?: 0
        connectAtFirst(known, serverId, authCode)?.let { return it }
        if (isStopped) return null
        // Its address may have changed.
        val found = PairedClementineSearch.find(applicationContext, serverId).filter { it !in known }
        connectAtFirst(found, serverId, authCode)?.let { return it }
        Log.i(TAG, "The Clementine that pushed isn't reachable")
        return null
    }

    /** A connection to the Clementine [serverId] at the first of [addresses] it answers at. */
    private fun connectAtFirst(addresses: List<Pair<String, Int>>, serverId: String, authCode: Int): BackgroundConnection? {
        for ((host, port) in addresses) {
            if (isStopped) return null
            val connection = BackgroundConnection.open(host, port, authCode) ?: continue
            if (BackgroundSync.isTheOneToSync(connection.info, serverId)) return connection
            connection.close()
        }
        return null
    }

    companion object {
        private const val TAG = "PushWorker"
        private const val SERVER_ID = "server_id"

        /** How long a run waits for the changes it's about. */
        private const val EDITS_TIMEOUT_MS = 5_000L

        /** Starts a run for the Clementine [serverId], after one that's running for it. */
        fun start(context: Context, serverId: String) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "push:$serverId", ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<PushWorker>()
                    .setInputData(workDataOf(SERVER_ID to serverId))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build(),
            )
        }

        /**
         * The addresses a Clementine is [known] at, in the order to try them: where the app [last]
         * connected first, as the others may be from other networks.
         */
        internal fun addressesToTry(known: List<Pair<String, Int>>, last: Pair<String, Int>?): List<Pair<String, Int>> =
            known.sortedByDescending { (host, port) ->
                last != null && port == last.second && host.equals(last.first.trim(), ignoreCase = true)
            }
    }
}
