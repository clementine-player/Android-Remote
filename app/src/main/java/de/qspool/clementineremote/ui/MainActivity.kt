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

import android.content.Intent
import android.media.session.MediaController
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.ComponentActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.util.Consumer
import de.qspool.clementineremote.App
import de.qspool.clementineremote.R
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.backend.Clementine
import de.qspool.clementineremote.backend.RemoteRepository
import de.qspool.clementineremote.backend.downloader.DownloadManager
import de.qspool.clementineremote.backend.mediasession.MediaSessionController
import de.qspool.clementineremote.backend.mediasession.ClementineMediaSessionNotification
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineMessageFactory
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.DownloadItem
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.sync.PhonePlayer
import de.qspool.clementineremote.ui.settings.ClementineSettings
import de.qspool.clementineremote.ui.shell.AppShell
import de.qspool.clementineremote.ui.shell.Destination
import de.qspool.clementineremote.ui.shell.DownloadWhat
import de.qspool.clementineremote.ui.shell.ShellActions
import de.qspool.clementineremote.ui.shell.ShellViewModel
import de.qspool.clementineremote.ui.theme.ClementineTheme
import de.qspool.clementineremote.utils.Utilities

/**
 * The app while connected to Clementine: the Compose shell ([AppShell]). It follows the
 * connection, and finishes when it ends, back to [ConnectActivity]; the volume keys set
 * Clementine's volume, through the media session. Opened with [EXTRA_ON_THIS_PHONE], it starts on
 * the On this phone tab, and without a connection stays open to play what's on this phone.
 */
class MainActivity : ComponentActivity(), ShellActions {

    private val shell: ShellViewModel by viewModels()

    /** Hears the connection end while shown. */
    private val handler = Handler(Looper.getMainLooper()) { message ->
        val clementineMessage = message.obj as? ClementineMessage
        if (clementineMessage != null &&
            (clementineMessage.isErrorMessage || clementineMessage.messageType == MsgType.DISCONNECT)
        ) {
            disconnected()
        }
        true
    }

    private var toast: Toast? = null

    /** Whether to show the connect screen once disconnected, rather than leave the app. */
    private var openConnectScreen = true

    /** Whether to pair with the Clementine just left, on the connect screen, once disconnected. */
    private var pairOnConnectScreen = false

    // Sync mediaController whenever switching between Clementine and PhonePlayer swaps the token.
    private val platformTokenListener = Consumer<android.media.session.MediaSession.Token?> { token ->
        syncMediaController(token)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            show(intent)
        }
        setContent {
            ClementineTheme(darkTheme = isSystemInDarkTheme(), dynamicColor = false) {
                // Test tags as resource IDs, for UI Automator.
                Surface(Modifier.semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.surface) {
                    AppShell(shell, this)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show(intent)
        // onThisPhone() reads the prior intent before setIntent() below. When a player
        // notification reopens an offline phone session, keep playing locally; connecting clears it.
        if (onThisPhone() && !Utilities.isRemoteConnected() &&
            intent.hasExtra(ClementineMediaSessionNotification.EXTRA_NOTIFICATION_ID)
        ) {
            intent.putExtra(EXTRA_ON_THIS_PHONE, true)
        }
        setIntent(intent)
    }

    /** Whether opened to play what's on this phone, connected to Clementine or not. */
    private fun onThisPhone() = intent.getBooleanExtra(EXTRA_ON_THIS_PHONE, false)

    /**
     * A notification opens the player, or the downloads; playing on this phone, the On this phone
     * tab, unless it's the phone player's notification, which opens the player.
     */
    private fun show(intent: Intent) {
        if (intent.hasExtra(ClementineMediaSessionNotification.EXTRA_NOTIFICATION_ID)) {
            if (intent.getIntExtra(ClementineMediaSessionNotification.EXTRA_NOTIFICATION_ID, 0) == -1) {
                shell.playerOpen = true
            } else {
                shell.playerOpen = false
                shell.destination = Destination.DOWNLOADS
            }
        } else if (intent.getBooleanExtra(EXTRA_ON_THIS_PHONE, false)) {
            shell.playerOpen = false
            shell.destination = Destination.DOWNLOADS
        }
    }

    override fun onResume() {
        super.onResume()

        // Keep the screen on if asked to in the settings.
        if (App.getPreferences().getBoolean(SharedPreferencesKeys.SP_KEEP_SCREEN_ON, false) &&
            Utilities.isRemoteConnected()
        ) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        openConnectScreen = true
        val connection = App.ClementineConnection
        if (connection == null || App.Clementine == null || !connection.isConnected) {
            if (onThisPhone()) {
                // Playing what's on this phone, without Clementine.
                shell.offline = true
            } else {
                Log.d(TAG, "onResume - disconnect")
                setResult(ConnectActivity.RESULT_DISCONNECT)
                finish()
            }
        } else {
            shell.offline = false
            connection.setUiHandler(handler)
        }

        // The volume keys set Clementine's volume, if the settings say so: they go to the media
        // session, and Android shows its volume panel for Clementine.
        syncMediaController(MediaSessionController.getPlatformToken())
        MediaSessionController.addPlatformTokenListener(platformTokenListener)
    }

    private fun syncMediaController(token: android.media.session.MediaSession.Token?) {
        mediaController = if (token != null && usesVolumeKeys()) MediaController(this, token) else null
    }

    private fun usesVolumeKeys() =
        App.getPreferences().getBoolean(SharedPreferencesKeys.SP_KEY_USE_VOLUMEKEYS, true)

    override fun onPause() {
        super.onPause()
        MediaSessionController.removePlatformTokenListener(platformTokenListener)
        App.ClementineConnection?.setUiHandler(null)
    }

    override fun onDestroy() {
        super.onDestroy()
        // Disconnected: back to the connect screen, unless leaving or rotating.
        val connection = App.ClementineConnection
        val connected = connection != null && App.Clementine != null && connection.isConnected
        if (!isChangingConfigurations && !connected && openConnectScreen && !onThisPhone()) {
            Log.d(TAG, "onDestroy - disconnect")
            startActivity(
                Intent(this, ConnectActivity::class.java)
                    .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
    }

    /**
     * Without a media session to hand them to, the volume keys set Clementine's volume here;
     * without Clementine, the phone's.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Let PhonePlayer use Android's media stream even while connected to Clementine.
        if (mediaController == null && !shell.offline && !PhonePlayer.isActive() &&
            usesVolumeKeys() && isVolumeKey(keyCode)
        ) {
            val step = App.getPreferences().getString(SharedPreferencesKeys.SP_VOLUME_INC, Clementine.DefaultVolumeInc)
                ?.toIntOrNull() ?: Clementine.DefaultVolumeInc.toInt()
            val current = App.Clementine.volume
            // Clamp before sending so stepped keys never emit out-of-range volume messages.
            val volume = (if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) current + step else current - step).coerceIn(0, 100)
            RemoteRepository.send(ClementineMessageFactory.buildVolumeMessage(volume))
            makeToast(getString(R.string.playler_volume) + " " + volume + "%")
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (mediaController == null && !shell.offline && !PhonePlayer.isActive() &&
            usesVolumeKeys() && isVolumeKey(keyCode)
        ) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun isVolumeKey(keyCode: Int) =
        keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP

    override fun onSwitchClementine() {
        openConnectScreen = true
        RemoteRepository.send(ClementineMessage.getMessage(MsgType.DISCONNECT))
    }

    override fun onSettings() {
        startActivity(Intent(this, ClementineSettings::class.java))
    }

    override fun onPair() {
        openConnectScreen = true
        pairOnConnectScreen = true
        RemoteRepository.send(ClementineMessage.getMessage(MsgType.DISCONNECT))
    }

    override fun onConnect() {
        openConnectScreen = false
        setResult(ConnectActivity.RESULT_CONNECT)
        finish()
    }

    override fun onDisconnect() {
        openConnectScreen = false
        RemoteRepository.send(ClementineMessage.getMessage(MsgType.DISCONNECT))
    }

    override fun onDownloadSong(what: DownloadWhat) {
        val message = when (what) {
            DownloadWhat.SONG -> ClementineMessageFactory.buildDownloadSongsMessage(DownloadItem.CurrentItem)
            DownloadWhat.ALBUM -> ClementineMessageFactory.buildDownloadSongsMessage(DownloadItem.ItemAlbum)
            DownloadWhat.PLAYLIST -> ClementineMessageFactory.buildDownloadSongsMessage(
                DownloadItem.APlaylist, App.Clementine.playlistManager.activePlaylistId)
        }
        DownloadManager.getInstance().addJob(message)
    }

    /** The connection ended: back to the connect screen, or out of the app. */
    private fun disconnected() {
        makeToast(getString(R.string.player_disconnected))
        setResult(
            if (openConnectScreen) ConnectActivity.RESULT_DISCONNECT else ConnectActivity.RESULT_QUIT,
            Intent().putExtra(ConnectActivity.EXTRA_PAIR, openConnectScreen && pairOnConnectScreen),
        )
        finish()
    }

    /** Shows [text], in place of the toast before. */
    private fun makeToast(text: String) {
        toast?.cancel()
        toast = Toast.makeText(this, text, Toast.LENGTH_SHORT).apply { show() }
    }

    companion object {
        private const val TAG = "MainActivity"

        /** Opens the On this phone tab, and stays open without a connection to play from it. */
        const val EXTRA_ON_THIS_PHONE = "on_this_phone"
    }
}
