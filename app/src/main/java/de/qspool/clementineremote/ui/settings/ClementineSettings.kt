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
package de.qspool.clementineremote.ui.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.ComponentActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.net.toUri
import de.qspool.clementineremote.App
import de.qspool.clementineremote.BuildConfig
import de.qspool.clementineremote.R
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.backend.downloader.DownloadVolume
import de.qspool.clementineremote.backend.downloader.DownloadVolumes
import de.qspool.clementineremote.backend.push.PushServiceState
import de.qspool.clementineremote.backend.push.PushServices
import de.qspool.clementineremote.ui.theme.ClementineTheme
import de.qspool.clementineremote.utils.Utilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The settings screen of Clementine Remote: [SettingsScreen], over the app's preferences. */
class ClementineSettings : ComponentActivity(), SettingsActions {

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Keep the screen on if asked to in the settings.
        if (App.getPreferences().getBoolean(SharedPreferencesKeys.SP_KEEP_SCREEN_ON, false) &&
            Utilities.isRemoteConnected()
        ) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        setContent {
            ClementineTheme(darkTheme = isSystemInDarkTheme(), dynamicColor = false) {
                // Test tags as resource IDs, for UI Automator.
                Surface(Modifier.semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.surface) {
                    // Read off the main thread, as they come from the system's storage service.
                    val volumes by produceState(emptyList<DownloadVolume>()) {
                        value = withContext(Dispatchers.IO) { downloadVolumes() }
                    }
                    val pushServices by produceState<PushServiceState?>(null) {
                        if (BuildConfig.TESTING_FEATURES) {
                            PushServices.states(applicationContext).collect { value = it }
                        }
                    }
                    SettingsScreen(
                        rememberPreferenceStore(App.getPreferences()), this, volumes, pushServices, ::defaultDownloadDir)
                }
            }
        }
    }

    override fun onBack() = finish()

    override fun onOpenUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.app_not_available, Toast.LENGTH_LONG).show()
        }
    }

    private fun downloadVolumes(): List<DownloadVolume> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) DownloadVolumes.available(this) else emptyList()

    private fun defaultDownloadDir(): String =
        getExternalFilesDir(Environment.DIRECTORY_MUSIC)?.absolutePath ?: ""
}
