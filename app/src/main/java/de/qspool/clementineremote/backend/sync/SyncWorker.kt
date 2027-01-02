package de.qspool.clementineremote.backend.sync

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import de.qspool.clementineremote.App
import de.qspool.clementineremote.backend.downloader.DownloadNetwork
import de.qspool.clementineremote.backend.mdns.PairedClementineSearch
import de.qspool.clementineremote.backend.push.Pushes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A background sync ([BackgroundSync]): connects to the last Clementine that synced, at its last
 * address, or if it's paired and not there, wherever it's found on the network now; syncs its
 * rules and disconnects. It always succeeds, so WorkManager waits for the next time rather than
 * retrying: Clementine not being on is the usual case, not a failure. When Android stops it,
 * after 10 minutes at most, what has downloaded stays, and the next run carries on.
 */
class SyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        sync()
        Result.success()
    }

    private suspend fun sync() {
        val preferences = App.getPreferences()
        if (!BackgroundSync.enabled(preferences)) return
        // The app is connected, and its connection syncs.
        if (App.ClementineConnection?.isConnected == true) {
            Syncer.syncNow()
            return
        }
        val last = BackgroundSync.lastClementine(preferences) ?: return
        if (!BackgroundSync.hasRulesToSync(Syncer.store(applicationContext).rules(last.serverId))) return
        if (!DownloadNetwork.chosen(preferences).allowsCurrentNetwork(applicationContext)) return

        val connection = connect(last) ?: return
        connection.use {
            if (it.isEncrypted) Pushes.register(applicationContext, it.info, it::send)
            Syncer.syncInBackground(it.syncConnection(), stopped = { isStopped })
        }
    }

    /**
     * A connection to [last], the Clementine to sync: at its last address, or if it isn't
     * there, wherever it's found on the network now.
     */
    private suspend fun connect(last: BackgroundSync.LastClementine): BackgroundConnection? {
        open(last, last.host, last.port)?.let { return it }
        if (isStopped) return null
        // Its address may have changed.
        for ((host, port) in PairedClementineSearch.find(applicationContext, last.serverId)) {
            if (isStopped) return null
            if (host == last.host && port == last.port) continue
            open(last, host, port)?.let { return it }
        }
        return null
    }

    /** A connection to [last] at [host] and [port], if it's the one there. */
    private fun open(last: BackgroundSync.LastClementine, host: String, port: Int): BackgroundConnection? {
        val connection = BackgroundConnection.open(host, port, last.authCode)
        if (connection == null) {
            Log.i(TAG, "Clementine isn't reachable at $host:$port")
            return null
        }
        if (!BackgroundSync.isTheOneToSync(connection.info, last.serverId)) {
            Log.i(TAG, "Another Clementine, or one that doesn't sync, is at $host")
            connection.close()
            return null
        }
        return connection
    }

    private companion object {
        const val TAG = "SyncWorker"
    }
}
