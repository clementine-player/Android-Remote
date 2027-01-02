/* This file is part of the Android Clementine Remote.
 * Copyright (C) 2013, Andreas Muttscheller <asfa194@gmail.com>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
*/
package de.qspool.clementineremote.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.activity.ComponentActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import de.qspool.clementineremote.App
import de.qspool.clementineremote.BuildConfig
import de.qspool.clementineremote.R
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.backend.Clementine
import de.qspool.clementineremote.backend.ClementineService
import de.qspool.clementineremote.backend.KnownHosts
import de.qspool.clementineremote.backend.RemoteRepository
import de.qspool.clementineremote.backend.downloader.DownloadManager
import de.qspool.clementineremote.backend.mdns.ClementineMDnsDiscovery
import de.qspool.clementineremote.backend.mediasession.ClementineMediaSessionNotification
import de.qspool.clementineremote.backend.pairing.PairedConnections
import de.qspool.clementineremote.backend.pairing.PairingClient
import de.qspool.clementineremote.backend.pairing.PairingLink
import de.qspool.clementineremote.backend.pairing.PairingResult
import de.qspool.clementineremote.backend.pairing.PairingStore
import de.qspool.clementineremote.backend.pairing.Psk
import de.qspool.clementineremote.backend.pairing.RemoteKeys
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ReasonDisconnect
import de.qspool.clementineremote.backend.push.Pushes
import de.qspool.clementineremote.ui.connect.AutoConnectTarget
import de.qspool.clementineremote.ui.connect.ConnectActions
import de.qspool.clementineremote.ui.connect.ConnectDialog
import de.qspool.clementineremote.ui.connect.ConnectList
import de.qspool.clementineremote.ui.connect.ConnectScreen
import de.qspool.clementineremote.ui.connect.ConnectViewModel
import de.qspool.clementineremote.ui.connect.Server
import de.qspool.clementineremote.ui.settings.ClementineSettings
import de.qspool.clementineremote.ui.theme.ClementineTheme
import de.qspool.clementineremote.utils.RetryWait
import de.qspool.clementineremote.utils.Utilities
import java.net.InetAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The connect screen, drawn in Compose ([ConnectScreen]). This activity finds Clementines on the
 * network, connects to the one picked, and opens the player once connected.
 */
class ConnectActivity : ComponentActivity(), ConnectActions {

    private lateinit var preferences: SharedPreferences

    private val handler = ConnectActivityHandler(this)

    private val state: ConnectViewModel by viewModels()

    private var authCode = 0

    private var discovery: ClementineMDnsDiscovery? = null

    private var doAutoConnect = true

    /** Whether to connect when shown next, as asked from playing on this phone. */
    private var connectOnResume = false

    /** Whether to play what's on this phone when shown next, as the app's shortcut asks. */
    private var playOnPhoneOnResume = false

    /** A pairing link opened the app: stay on this screen to ask, leaving any Clementine connected to. */
    private var pairingLinkOnResume = false

    /**
     * While auto-connecting, the Clementine being connected to, to look for on the network if its
     * saved address doesn't work.
     */
    private var autoConnectTarget: AutoConnectTarget? = null

    /** Whether connecting was canceled: what the attempt says afterwards isn't shown. */
    private var canceled = false

    /** Pending bind waiting for [ClementineService], unbound if the activity goes away first. */
    private var pendingServiceConnection: ServiceConnection? = null

    /** `(host, port)` that already failed during this auto-connect pass, to avoid silent loops. */
    private var failedAutoConnectTarget: Pair<String, Int>? = null

    /** Whether it failed the handshake, rather than not answering. */
    private var failedAutoConnectHandshake = false

    // Reusable Runnable references so handler.removeCallbacks() cancels pending delayed retries.
    private val autoConnectRunnable = Runnable { autoConnect() }

    private val retryDiscoveryRunnable = Runnable { autoConnect(state.servers.value) }

    /** The network name of the Clementine being connected to, if it was picked from the network. */
    private var serverName: String? = null

    private var knownIps: List<String> = emptyList()

    private val pairingStore by lazy { PairingStore(this) }

    /** Pairing under way, if any. */
    private var pairingJob: Job? = null

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        // Drawn wholly in Compose, which keeps clear of the system bars and the keyboard itself.
        // The status bar sits on Clementine's gradient, so its icons are light.
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)

        preferences = App.getPreferences()
        knownIps = KnownHosts.load(preferences)

        if (savedInstanceState == null) {
            state.setHost(preferences.getString(SharedPreferencesKeys.SP_KEY_IP, "").orEmpty())
        }
        state.setKnownHosts(knownIps)

        // The last auth code.
        authCode = preferences.getInt(SharedPreferencesKeys.SP_LAST_AUTH_CODE, 0)

        if (savedInstanceState == null) {
            takePlayOnPhone(intent)
            takePairingLink(intent)
        }
        readPairingWords()

        setContent {
            ClementineTheme(darkTheme = isSystemInDarkTheme(), dynamicColor = false) {
                // Test tags as resource IDs, for UI Automator.
                Surface(Modifier.semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.surface) {
                    ConnectScreen(state, this)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takePlayOnPhone(intent)
        takePairingLink(intent)
    }

    /**
     * A pairing code scanned with the camera opens the app with its link: ask before pairing, as
     * anything can show a code.
     */
    private fun takePairingLink(intent: Intent) {
        val uri = intent.data
        if (intent.action != Intent.ACTION_VIEW || uri?.scheme != PairingLink.SCHEME) {
            return
        }
        // Not connecting to the last Clementine while asking: this may be another.
        doAutoConnect = false
        pairingLinkOnResume = true
        val link = PairingLink.fromUri(uri.toString())
        if (link == null) {
            state.showDialogReplacingEnterAddress(
                ConnectDialog.Message(getString(R.string.pairing_failed_title), getString(R.string.pairing_bad_link)),
            )
            return
        }
        offerToPair(link, replaceEnterAddress = true)
    }

    /** Asks whether to pair from [link], a scanned code. */
    private fun offerToPair(link: PairingLink, replaceEnterAddress: Boolean = false) {
        val replacing = if (pairingStore.get(link.serverId) != null) pairedName(link) else null
        val dialog = ConnectDialog.PairFromLink(link, replacing)
        if (replaceEnterAddress) {
            state.showDialogReplacingEnterAddress(dialog)
        } else {
            state.showDialog(dialog)
        }
    }

    /**
     * What to call the Clementine [link] is for, which this phone is paired with: its network
     * name if it was last connected to by that at one of the link's addresses, or else the first.
     */
    private fun pairedName(link: PairingLink): String {
        val lastIp = preferences.getString(SharedPreferencesKeys.SP_KEY_IP, null)
        val lastName = preferences.getString(SharedPreferencesKeys.SP_KEY_NAME, null)
        return lastName?.takeIf { it.isNotEmpty() && lastIp in link.hosts } ?: link.hosts.first()
    }

    private fun readPairingWords() {
        lifecycleScope.launch {
            val words = withContext(Dispatchers.IO) {
                assets.open(PAIRING_WORDS_ASSET).use { RemoteKeys.readPairingWords(it) }
            }
            state.setPairingWords(words.sorted())
        }
    }

    override fun onEnterAddress() {
        state.showDialog(ConnectDialog.EnterAddress)
    }

    override fun onTypeWords(chooser: ConnectDialog.PairChooser) {
        state.replaceDialog(
            ConnectDialog.PairByWords(chooser.host, chooser.port, chooser.name, chooser.again, returnTo = chooser),
        )
    }

    override fun onPairAgain(host: String, port: Int, name: String) {
        state.showDialog(ConnectDialog.PairChooser(host, port, name, again = true, needed = false))
    }

    /**
     * What to call the Clementine at [host]: its network name, if it was picked by that or was
     * last connected to there, or else the address.
     */
    private fun nameOf(host: String): String {
        serverName?.takeIf { it.isNotEmpty() }?.let { return it }
        val lastName = preferences.getString(SharedPreferencesKeys.SP_KEY_NAME, null)
        val lastIp = preferences.getString(SharedPreferencesKeys.SP_KEY_IP, null)
        return lastName?.takeIf { it.isNotEmpty() && lastIp == host } ?: host
    }

    /**
     * What answered at a paired Clementine's address failed the handshake: say so calmly, and
     * offer to pair again. Nothing is forgotten, and the clear is never tried instead.
     */
    fun identityChanged() {
        if (isFinishing || canceled) {
            return
        }
        // While auto-connecting, another computer may have taken the saved address: look for
        // this one on the network by its tag instead, as when nothing answers there.
        if (waitForDiscovery(handshakeFailed = true)) {
            return
        }
        autoConnectTarget = null
        failedAutoConnectTarget = null
        val host = state.host.value
        state.showDialog(ConnectDialog.IdentityChanged(host, port(), nameOf(host)))
    }

    override fun onPairWithWords(dialog: ConnectDialog.PairByWords, code: String) {
        val psk = Psk(RemoteKeys.PAIRING_IDENTITY, RemoteKeys.pairingKey(code))
        // Pairing again with the Clementine at that address replaces this phone's record there.
        val replaces = pairingStore.pairingAt(dialog.host, dialog.port)?.deviceId
        pair(listOf(dialog.host), dialog.port, dialog.name, psk, expectedServerId = null, replaces)
    }

    override fun onPairWithLink(link: PairingLink) {
        val psk = Psk(RemoteKeys.LINK_IDENTITY, RemoteKeys.linkKey(link.linkSecret))
        val lastIp = preferences.getString(SharedPreferencesKeys.SP_KEY_IP, null)
        val lastName = preferences.getString(SharedPreferencesKeys.SP_KEY_NAME, null)
        val knownName = lastName?.takeIf { it.isNotEmpty() && lastIp in link.hosts }
        pair(link.hosts, link.port, knownName, psk, link.serverId, pairingStore.get(link.serverId)?.deviceId)
    }

    override fun onScanCode(returnTo: ConnectDialog.PairChooser?) {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            state.replaceDialog(
                ConnectDialog.Message(getString(R.string.pairing_failed_title), getString(R.string.pairing_no_camera)),
            )
            if (returnTo != null) {
                state.showDialog(returnTo)
            }
            return
        }
        val scan = ConnectDialog.ScanCode(returnTo = returnTo)
        if (returnTo != null) {
            state.replaceDialog(scan)
        } else {
            state.showDialog(scan)
        }
    }

    override fun onCodeScanned(text: String): Boolean {
        val link = PairingLink.fromUri(text) ?: return false
        // Not connecting to the last Clementine while asking: this may be another.
        doAutoConnect = false
        // Closes the camera, or the question would wait for it.
        if (state.dialog.value is ConnectDialog.ScanCode) {
            state.replaceDialog(null)
        }
        offerToPair(link)
        return true
    }

    /**
     * Pairs over [psk] with the Clementine at the first of [hosts] that takes it, and then connects
     * to it there. Only the foreground pairs, so this does nothing once the activity is out of sight.
     */
    private fun pair(
        hosts: List<String>,
        port: Int,
        name: String?,
        psk: Psk,
        expectedServerId: String?,
        replacesDeviceId: String?,
    ) {
        if (isFinishing || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || hosts.isEmpty()) {
            return
        }
        handler.removeCallbacks(autoConnectRunnable)
        autoConnectTarget = null
        canceled = false
        pairingJob?.cancel()
        state.showProgress(R.string.connect_pairing, hosts.first(), port, name)
        val clientName = deviceName()
        pairingJob = lifecycleScope.launch {
            val (host, result) = withContext(Dispatchers.IO) {
                pairAtFirst(hosts) { PairingClient.pair(it, port, psk, clientName, expectedServerId, replacesDeviceId) }
            }
            pairingJob = null
            state.hideProgress()
            if (!canceled) {
                paired(host, port, name, result)
            }
        }
    }

    private fun paired(host: String, port: Int, name: String?, result: PairingResult) {
        @StringRes val failure = when (result) {
            is PairingResult.Paired -> {
                pairingStore.put(result.pairing)
                pairingStore.rememberAddress(result.pairing.serverId, host, port)
                refreshPairedStatus()
                state.setHost(host)
                serverName = name?.takeIf { it.isNotEmpty() && it != host }
                preferences.edit { putString(SharedPreferencesKeys.SP_KEY_PORT, port.toString()) }
                connect()
                return
            }
            PairingResult.CantConnect -> R.string.pairing_cant_connect
            PairingResult.CodeNotTaken -> R.string.pairing_code_not_taken
            PairingResult.Refused -> R.string.pairing_refused
            PairingResult.OtherServer -> R.string.pairing_other_server
        }
        state.showDialog(ConnectDialog.Message(getString(R.string.pairing_failed_title), getString(failure, host)))
    }

    /** This phone's name, for Clementine's list of paired devices. */
    private fun deviceName(): String {
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME)
        } else {
            null
        }
        return name?.takeIf { it.isNotBlank() } ?: Build.MODEL
    }

    /** The app's shortcut plays what's on this phone, without connecting. */
    private fun takePlayOnPhone(intent: Intent) {
        if (intent.action == ACTION_PLAY_ON_PHONE) {
            playOnPhoneOnResume = true
            doAutoConnect = false
        }
    }

    override fun onResume() {
        super.onResume()
        showOnPhone()
        refreshPairedStatus()

        if (playOnPhoneOnResume) {
            playOnPhoneOnResume = false
            doAutoConnect = true
            openOnPhone()
            return
        }

        // Connected already: open the player, unless there's a pairing link to ask about here.
        val pairingLink = pairingLinkOnResume
        pairingLinkOnResume = false
        if (!state.isConnecting && App.ClementineConnection?.isConnected == true) {
            if (!pairingLink) {
                showPlayerDialog()
                return
            }
            RemoteRepository.send(ClementineMessage.getMessage(MsgType.DISCONNECT))
        }

        // Discovery is multicast on the network this phone is on, which Android 17 only allows
        // with the local network permission. Auto-connecting isn't: a saved address may be one
        // Android doesn't count as local, over a VPN say, and it's for Android to refuse it.
        if (hasLocalNetwork()) {
            // mDNS discovery runs even when auto-connecting, so that if the saved address no
            // longer works, the Clementines on the network are there to pick from, and the last
            // one can be found there by name.
            stopDiscovery()
            discovery = ClementineMDnsDiscovery(handler).also { it.discoverServices() }
        }
        state.setSearching(hasLocalNetwork())

        handler.removeCallbacks(autoConnectRunnable)
        if (connectOnResume) {
            // Back from playing on this phone, to connect: to the Clementine last connected to,
            // found by name on the network if its address has changed.
            handler.postDelayed(autoConnectRunnable, AUTO_CONNECT_DELAY_MILLIS)
        } else if (preferences.getBoolean(SharedPreferencesKeys.SP_KEY_AC, true) && doAutoConnect) {
            // Delayed, so the service has time to start.
            handler.postDelayed(autoConnectRunnable, AUTO_CONNECT_DELAY_MILLIS)
        }
        connectOnResume = false
        doAutoConnect = true

        // Remove notifications still shown.
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.cancel(ClementineMediaSessionNotification.NOTIFIFCATION_ID)
        notifications.cancel(DownloadManager.NOTIFICATION_ID_DOWNLOADS)
        notifications.cancel(DownloadManager.NOTIFICATION_ID_DOWNLOADS_FINISHED)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(autoConnectRunnable)
        handler.removeCallbacks(retryDiscoveryRunnable)
        stopDiscovery()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopDiscovery()
        unbindPendingService()
        super.onDestroy()
    }

    private fun stopDiscovery() {
        // Null out discovery so back-to-back calls (e.g., onPause + onDestroy) don't double-stop
        // and under-lock WifiManager.MulticastLock.
        discovery?.stopServiceDiscovery()
        discovery = null
    }

    private fun unbindPendingService() {
        // Clean up any bind whose onServiceConnected hasn't fired yet so the activity won't leak.
        val connection = pendingServiceConnection ?: return
        pendingServiceConnection = null
        try {
            unbindService(connection)
        } catch (_: IllegalArgumentException) {
        }
    }

    override fun onPostResume() {
        super.onPostResume()

        // Once per install: Android stops showing its prompt after a refusal, so asking again
        // only denies it again. After that the connect screen says what's missing instead.
        val missing = missingPermissions()
        if (missing.isNotEmpty() && !preferences.getBoolean(SharedPreferencesKeys.SP_PERMISSIONS_ASKED, false)) {
            state.showDialog(ConnectDialog.Permissions(missing.toList()))
        }
    }

    /** The runtime permissions the app uses that have not been granted yet. */
    fun missingPermissions(): Array<String> {
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
                // Finding and talking to Clementine at all.
                add(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }
            // Lowers Clementine's volume during calls.
            add(Manifest.permission.READ_PHONE_STATE)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                // Downloads to folders outside the app's own; not needed from Android 10.
                add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // The player controls and download progress notifications.
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        return wanted.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()
    }

    // Only Android 17 and later have the local network permission among the results.
    @SuppressLint("InlinedApi")
    private val permissionRequest = registerForActivityResult(RequestMultiplePermissions()) { results ->
        val localNetwork = results[Manifest.permission.ACCESS_LOCAL_NETWORK] ?: return@registerForActivityResult
        // onResume comes next either way, and starts looking on the network if it can.
        state.setSearching(localNetwork)
    }

    override fun onRequestPermissions(permissions: List<String>) {
        preferences.edit { putBoolean(SharedPreferencesKeys.SP_PERMISSIONS_ASKED, true) }
        permissionRequest.launch(permissions.toTypedArray())
    }

    override fun onOpenAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.fromParts("package", packageName, null)),
        )
    }

    /**
     * Android 17 lets apps targeting it reach the local network, Clementine included, only with
     * the local network permission. Before, the INTERNET permission covers it.
     */
    private fun hasLocalNetwork(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Whether Android refused to reach [host] for want of the local network permission: it only
     * stops the app reaching the network this phone is on, so an address beyond it, over a VPN
     * say, needs nothing. Only addresses written as numbers are checked, which keeps a name's
     * lookup off this thread; a name that did need the permission fails as it did before.
     */
    private fun isLocalNetworkBlocked(host: String): Boolean {
        if (hasLocalNetwork() || !InetAddresses.isNumericAddress(host)) {
            return false
        }
        // Guard missing ConnectivityManager or unparseable literals so diagnostics never crash.
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: return false
        val network = connectivity.activeNetwork ?: return false
        val address = try {
            InetAddress.getByName(host)
        } catch (_: Exception) {
            return false
        }
        return connectivity.getLinkProperties(network)?.routes.orEmpty().any {
            !it.hasGateway() && it.matches(address)
        }
    }

    /**
     * Asks for the local network permission, which Android asks for again or refuses at once.
     * Only on Android 17 and later, where [hasLocalNetwork] can be false.
     */
    @SuppressLint("InlinedApi")
    private fun requestLocalNetwork() {
        onRequestPermissions(listOf(Manifest.permission.ACCESS_LOCAL_NETWORK))
    }

    override fun onConnect(host: String) {
        val trimmed = host.trim()
        if (trimmed.isEmpty()) {
            return
        }
        state.setHost(trimmed)
        serverName = null
        connect()
    }

    override fun onServer(server: Server) {
        state.setHost(server.host)
        serverName = server.name
        preferences.edit { putString(SharedPreferencesKeys.SP_KEY_PORT, server.port.toString()) }
        connect()
    }

    override fun onSearchAgain() {
        if (!hasLocalNetwork()) {
            requestLocalNetwork()
            return
        }
        stopDiscovery()
        state.setServers(emptyList())
        discovery = ClementineMDnsDiscovery(handler).also { it.discoverServices() }
    }

    override fun onSettings() {
        autoConnectTarget = null
        startActivity(Intent(this, ClementineSettings::class.java))
        doAutoConnect = false
    }

    override fun onCancel() {
        autoConnectTarget = null
        canceled = true
        // A pairing handshake under way can't be stopped, but what it says is ignored.
        pairingJob?.cancel()
        pairingJob = null
        // An attempt still under way blocks the connection thread until it times out: give up on
        // it now. Once connected, disconnecting does it.
        App.ClementineConnection?.abortConnecting()
        RemoteRepository.send(ClementineMessage.getMessage(MsgType.DISCONNECT))
        state.hideProgress()
    }

    override fun onPlayOnPhone() {
        if (state.isConnecting) {
            onCancel()
        }
        openOnPhone()
    }

    /**
     * Counts the songs on this phone, to offer playing them without Clementine, and offers the
     * same from the app's icon. Only with testing features, until playing on this phone is
     * released.
     */
    private fun showOnPhone() {
        if (!BuildConfig.TESTING_FEATURES) {
            return
        }
        lifecycleScope.launch {
            val context = this@ConnectActivity
            val songs = withContext(Dispatchers.IO) { DownloadManager.getInstance(context).storedSongs.size }
            state.setOnPhone(songs)
            if (songs > 0) {
                val shortcut = ShortcutInfoCompat.Builder(context, SHORTCUT_PLAY_ON_PHONE)
                    .setShortLabel(getString(R.string.sync_play_on_phone))
                    .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_phone))
                    .setIntent(Intent(context, ConnectActivity::class.java).setAction(ACTION_PLAY_ON_PHONE))
                    .build()
                ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
            } else {
                ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(SHORTCUT_PLAY_ON_PHONE))
            }
        }
    }

    /** Plays what's on this phone, without Clementine: the app, on the On this phone tab. */
    private fun openOnPhone() {
        autoConnectTarget = null
        stopDiscovery()
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_ON_THIS_PHONE, true)
                .setFlags(
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION,
                ),
            ID_PLAYER_DIALOG,
        )
    }

    override fun onAuthCode(code: Int) {
        authCode = code
        connect()
    }

    /** Shows how far connecting has got. */
    fun showProgress(@StringRes progress: Int) {
        if (!canceled) {
            state.updateProgress(progress)
        }
    }

    /** Connecting has ended, whether connected or not. */
    fun connectionEnded() = state.hideProgress()

    /** Connects to the address typed in. */
    private fun connect() {
        // Not once the activity has finished, nor while it's out of sight: then the app is in
        // the background, where Android doesn't let it start the service. Connecting again is
        // left to when it's back.
        if (isFinishing || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            return
        }

        autoConnectTarget = null
        canceled = false
        val ip = state.host.value
        val targetPort = port()
        knownIps = KnownHosts.add(knownIps, ip)
        state.setKnownHosts(knownIps)
        preferences.edit {
            putString(SharedPreferencesKeys.SP_KEY_IP, ip)
            putString(SharedPreferencesKeys.SP_KEY_NAME, serverName.orEmpty())
            putInt(SharedPreferencesKeys.SP_LAST_AUTH_CODE, authCode)
            KnownHosts.save(this, knownIps)
        }

        state.showProgress(R.string.connect_connecting, ip, targetPort, serverName)

        // Started, so it isn't stopped on unbindService.
        val serviceIntent = Intent(this, ClementineService::class.java)
        startService(serviceIntent)
        // Drop any earlier unfinished bind before creating a new ServiceConnection.
        unbindPendingService()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (pendingServiceConnection === this) {
                    pendingServiceConnection = null
                }
                // Skip starting if the activity closed while binding, and always unbind on exit.
                try {
                    if (!isFinishing && !isDestroyed) {
                        val clementine = (service as ClementineService.ClementineServiceBinder).clementineService
                        clementine.setUiHandler(handler)
                        clementine.handleServiceAction(
                            Intent(this@ConnectActivity, ClementineService::class.java)
                                .putExtra(ClementineService.SERVICE_ID, ClementineService.SERVICE_START)
                                .putExtra(ClementineService.EXTRA_STRING_IP, ip)
                                .putExtra(ClementineService.EXTRA_INT_PORT, port())
                                .putExtra(ClementineService.EXTRA_INT_AUTH, authCode),
                        )
                    }
                } finally {
                    try {
                        unbindService(this)
                    } catch (_: IllegalArgumentException) {
                    }
                }
            }

            // Nullable: Robolectric passes null when a second connect unbinds the first bind.
            override fun onServiceDisconnected(name: ComponentName?) {
                if (pendingServiceConnection === this) {
                    pendingServiceConnection = null
                }
            }
        }
        pendingServiceConnection = connection
        bindService(serviceIntent, connection, BIND_AUTO_CREATE)
    }

    private fun port(): Int =
        preferences.getString(SharedPreferencesKeys.SP_KEY_PORT, null)?.toIntOrNull() ?: Clementine.DefaultPort

    /** Connected to Clementine: open the player. */
    fun showPlayerDialog() {
        autoConnectTarget = null
        failedAutoConnectTarget = null
        stopDiscovery()
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(this, MainActivity::class.java).setFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION,
            ),
            ID_PLAYER_DIALOG,
        )
    }

    /** Couldn't connect to Clementine: say what's likely wrong. */
    fun noConnection() {
        if (isFinishing || canceled) {
            return
        }
        if (waitForDiscovery(handshakeFailed = false)) {
            return
        }
        autoConnectTarget = null
        failedAutoConnectTarget = null
        // WifiManager is null on devices without Wi-Fi hardware (e.g., Ethernet-only TV boxes).
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
        @Suppress("DEPRECATION")
        val ip = wifi?.connectionInfo?.ipAddress ?: 0
        val message = when {
            // Android drops this silently, so nothing else says why the attempt went nowhere.
            isLocalNetworkBlocked(state.host.value) -> getString(R.string.local_network_on_link)
            !Utilities.onWifi() -> getString(R.string.wifi_disabled)
            !Utilities.ToInetAddress(ip).isSiteLocalAddress -> getString(R.string.no_private_ip)
            else -> getString(R.string.check_ip, getString(R.string.clementine_version))
        }
        state.showDialog(
            ConnectDialog.Message(getString(R.string.connectdialog_error), message, playOnPhone = state.onPhone.value > 0),
        )
    }

    /**
     * While auto-connecting, the saved address failed: looks for the Clementine on the network
     * instead, and says nothing yet. Only when local-network searching is actually active;
     * otherwise fails at once, so that a denied local-network permission shows its explanation.
     */
    private fun waitForDiscovery(handshakeFailed: Boolean): Boolean {
        if (autoConnectTarget == null || !state.searching.value) {
            return false
        }
        failedAutoConnectTarget = state.host.value to port()
        failedAutoConnectHandshake = handshakeFailed
        // Delayed, so the service has time to stop.
        handler.removeCallbacks(retryDiscoveryRunnable)
        handler.postDelayed(retryDiscoveryRunnable, AUTO_CONNECT_DELAY_MILLIS)
        return true
    }

    /** Clementine speaks an older protocol: it needs updating. */
    fun oldProtoVersion() {
        autoConnectTarget = null
        state.showDialog(
            ConnectDialog.Message(
                getString(R.string.error_versions),
                getString(R.string.old_proto, getString(R.string.clementine_version)),
            ),
        )
    }

    /** Clementine closed the connection; if for the auth code, ask for it, and if for pairing, offer to. */
    fun disconnected(clementineMessage: ClementineMessage) {
        if (!clementineMessage.isErrorMessage) {
            // Clementine answered, so it was found.
            autoConnectTarget = null
            failedAutoConnectTarget = null
            val reason = clementineMessage.message.responseDisconnect.reasonDisconnect
            if (reason == ReasonDisconnect.Wrong_Auth_Code) {
                state.showDialog(ConnectDialog.AuthCode)
            } else if (reason == ReasonDisconnect.Not_Authenticated) {
                // Clementine only allows paired devices, and this one connected in the clear.
                // Open the pairing chooser directly, with no alert first.
                val host = state.host.value
                state.showDialog(ConnectDialog.PairChooser(host, port(), nameOf(host), again = false, needed = true))
            } else if (reason == ReasonDisconnect.Device_Forgotten) {
                deviceForgotten()
            } else if (reason == ReasonDisconnect.Not_Local_Network) {
                state.showDialog(
                    ConnectDialog.Message(getString(R.string.not_local_network_title), getString(R.string.not_local_network)),
                )
            } else if (reason == ReasonDisconnect.Too_Many_Wrong_Auth_Codes) {
                // Not the auth code dialog: Clementine wouldn't check a code yet.
                val wait = RetryWait.describe(resources, clementineMessage.message.responseDisconnect)
                state.showDialog(
                    ConnectDialog.Message(
                        getString(R.string.too_many_wrong_auth_codes_title),
                        getString(R.string.too_many_wrong_auth_codes, wait),
                    ),
                )
            }
        }
    }

    /**
     * Clementine says it removed this device from its paired devices. Only believed over this
     * device's own pairing, which only that Clementine can answer: then the secret is forgotten.
     */
    private fun deviceForgotten() {
        val host = state.host.value
        val port = port()
        val pairing = pairingStore.pairingAt(host, port) ?: return
        pairingStore.forget(pairing.serverId)
        Pushes.forget(this, pairing.serverId)
        refreshPairedStatus()
        state.showDialog(ConnectDialog.Removed(host, port, nameOf(host)))
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == ID_PLAYER_DIALOG) {
            onPlayerResult(resultCode, data)
        }
    }

    @VisibleForTesting
    internal fun onPlayerResult(resultCode: Int, data: Intent?) {
        if (resultCode == RESULT_CANCELED || resultCode == RESULT_QUIT) {
            finish()
        } else if (resultCode == RESULT_CONNECT) {
            connectOnResume = true
        } else {
            doAutoConnect = false
            if (data?.getBooleanExtra(EXTRA_PAIR, false) == true) {
                // Pair from the connection sheet: with the Clementine just left.
                val host = preferences.getString(SharedPreferencesKeys.SP_KEY_IP, null)
                    ?.trim().orEmpty().ifEmpty { state.host.value.trim() }
                if (host.isNotEmpty()) {
                    state.showDialog(ConnectDialog.PairChooser(host, port(), nameOf(host), again = false, needed = false))
                }
            } else {
                watchForNewAddress()
            }
        }
    }

    /**
     * Back from the player, which lost its connection: if that was to a paired Clementine, waits
     * for it to turn up on the network at another address, as when its computer's address
     * changed, and connects to it there. Not at the address just lost, so that a Clementine still
     * there that closed the connection isn't connected to again.
     */
    @VisibleForTesting
    internal fun watchForNewAddress() {
        if (App.ClementineConnection?.isConnected == true) {
            return
        }
        val host = preferences.getString(SharedPreferencesKeys.SP_KEY_IP, null)?.takeIf { it.isNotEmpty() } ?: return
        val serverId = pairingStore.pairingAt(host, port())?.serverId ?: return
        failedAutoConnectTarget = null
        autoConnectTarget = AutoConnectTarget(name = null, serverId, notAt = host to port())
    }

    /** The Clementines found on the network changed. */
    fun serviceFound() {
        val servers = discovery?.services.orEmpty().mapNotNull { service ->
            val tag = service.getPropertyString(ClementineMDnsDiscovery.SERVER_ID_TAG)?.takeIf { it.isNotEmpty() }
            ClementineMDnsDiscovery.hostOf(service)?.let { Server(service.name, it, service.port, tag) }
                // A paired Clementine that turned up at a new address is reached inside TLS there.
                ?.also { PairedConnections.foundOnNetwork(this, tag, it.host, it.port) }
        }
        serversFound(servers)
    }

    /** [servers] are the Clementines on the network now. */
    @VisibleForTesting
    internal fun serversFound(servers: List<Server>) {
        state.setServers(ConnectList.withPairedStatus(servers, pairingStore))
        autoConnect(state.servers.value)
    }

    private fun refreshPairedStatus() {
        val current = state.servers.value
        if (current.isNotEmpty()) {
            state.setServers(ConnectList.withPairedStatus(current, pairingStore))
        }
    }

    /**
     * With auto-connect on, connects to the Clementine last connected to at its saved address, as
     * that's quickest when the address hasn't changed. If it can't be reached there, it's looked
     * for on the network: by the tag of its server id if this phone is paired with it, or by name
     * if it was picked from the network.
     */
    private fun autoConnect() {
        val ip = preferences.getString(SharedPreferencesKeys.SP_KEY_IP, null)
        if (isFinishing || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || ip.isNullOrEmpty() ||
            state.isConnecting || App.ClementineConnection?.isConnected == true
        ) {
            return
        }
        failedAutoConnectTarget = null
        val name = preferences.getString(SharedPreferencesKeys.SP_KEY_NAME, null)?.ifEmpty { null }
        val serverId = pairingStore.pairingAt(ip, port())?.serverId
        state.setHost(ip)
        serverName = name
        connect()
        if (name != null || serverId != null) {
            autoConnectTarget = AutoConnectTarget(name, serverId)
        }
    }

    /**
     * While auto-connecting, connects to the last Clementine at its new address if it's among
     * [servers]. If its saved address is still being tried, gives up on that rather than waiting
     * for it to time out; [noConnection] then connects to the new address.
     */
    private fun autoConnect(servers: List<Server>) {
        val target = autoConnectTarget ?: return
        val server = servers.firstOrNull(target::matches) ?: return
        if (isFinishing || App.ClementineConnection?.isConnected == true) {
            return
        }
        if (state.isConnecting) {
            // Check both host and port because Clementine may have restarted on a new port at the same IP.
            if (server.host != state.host.value || server.port != port()) {
                App.ClementineConnection?.abortConnecting()
            }
            return
        }
        // Avoid retrying if mDNS resolved the exact (host, port) that just failed this pass.
        if (failedAutoConnectTarget == (server.host to server.port)) {
            autoConnectTarget = null
            failedAutoConnectTarget = null
            if (failedAutoConnectHandshake) identityChanged() else noConnection()
            return
        }
        onServer(server)
    }

    companion object {
        const val RESULT_DISCONNECT = 1
        const val RESULT_QUIT = 2

        /** With [RESULT_DISCONNECT]: pair with the Clementine just disconnected from. */
        const val EXTRA_PAIR = "pair"

        /** From playing on this phone: connect to Clementine. */
        const val RESULT_CONNECT = 3

        /** The app's shortcut: play what's on this phone, without connecting. */
        const val ACTION_PLAY_ON_PHONE = "de.qspool.clementineremote.PLAY_ON_PHONE"
        private const val SHORTCUT_PLAY_ON_PHONE = "play_on_phone"
        private const val ID_PLAYER_DIALOG = 1
        private const val AUTO_CONNECT_DELAY_MILLIS = 250L
        private const val PAIRING_WORDS_ASSET = "pairingwords.txt"

        /**
         * Pairs by [pair] at each of [hosts] in turn, as a pairing link lists them, until one
         * answers: a host that can't be reached, or that fails the handshake, may be an address
         * the computer no longer has, or another computer. Says where it stopped, and how that
         * went; a failed handshake comes before nothing answering, as more likely the reason.
         */
        internal fun pairAtFirst(hosts: List<String>, pair: (String) -> PairingResult): Pair<String, PairingResult> {
            var failed: Pair<String, PairingResult>? = null
            for (host in hosts) {
                val result = pair(host)
                when (result) {
                    PairingResult.CantConnect -> if (failed == null) failed = host to result
                    PairingResult.CodeNotTaken -> if (failed?.second != PairingResult.CodeNotTaken) failed = host to result
                    else -> return host to result
                }
            }
            return failed ?: (hosts.first() to PairingResult.CantConnect)
        }
    }
}
