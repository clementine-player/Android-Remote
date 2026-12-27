package de.qspool.clementineremote.ui.settings

import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import de.qspool.clementineremote.App
import de.qspool.clementineremote.BuildConfig
import de.qspool.clementineremote.R
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.backend.Clementine
import de.qspool.clementineremote.backend.SongTap
import de.qspool.clementineremote.backend.downloader.DownloadNetwork
import de.qspool.clementineremote.backend.downloader.DownloadVolume
import de.qspool.clementineremote.backend.downloader.MediaStoreDownloadStorage
import de.qspool.clementineremote.backend.library.LibraryQuery
import de.qspool.clementineremote.backend.push.PushServiceState
import de.qspool.clementineremote.ui.hints.Hints
import kotlinx.coroutines.withContext

/** What the settings do outside themselves. */
interface SettingsActions {
    fun onBack()

    fun onOpenUrl(url: String)
}

/** The settings, on one page: a group for each part of the app, then about and licences. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    store: PreferenceStore,
    actions: SettingsActions,
    /** The storage volumes downloads can go to, on Android 10 and later. */
    downloadVolumes: List<DownloadVolume> = emptyList(),
    /** What can deliver Clementine's pushes, once that's known. */
    pushServices: PushServiceState? = null,
    defaultDownloadDir: () -> String,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.menu_settings)) },
                navigationIcon = {
                    IconButton(onClick = actions::onBack, modifier = Modifier.testTag("btnSettingsBack")) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.library_back))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding)
                .verticalScroll(rememberScrollState())
                .testTag("settingsList"),
        ) {
            PlayerSettings(store)
            LibrarySettings(store)
            DownloadSettings(store, downloadVolumes, pushServices, defaultDownloadDir)
            ConnectionSettings(store)
            AdvancedSettings(store)
            AboutSettings(actions)
        }
    }
}

@Composable
private fun PlayerSettings(store: PreferenceStore) {
    SettingsHeading(stringResource(R.string.pref_cat_player))
    booleanSetting(store, SharedPreferencesKeys.SP_KEY_USE_VOLUMEKEYS, true, R.string.pref_volume_title, R.string.pref_volume_summary)
    booleanSetting(store, SharedPreferencesKeys.SP_LASTFM, true, R.string.pref_lastfm_title, R.string.pref_lastfm_summary)
    val lowerVolume = booleanSetting(
        store, SharedPreferencesKeys.SP_LOWER_VOLUME, true, R.string.pref_lower_volume_title, R.string.pref_lower_volume_summary,
    )

    // The volume during calls, or a pause.
    val callVolumes = stringArrayResource(R.array.pref_volume_values).toList()
    val callVolumeLabels = callVolumes.map { if (it == PAUSE) stringResource(R.string.tasker_pause) else "$it%" }
    StringChoiceSetting(
        store, SharedPreferencesKeys.SP_CALL_VOLUME, DEFAULT_CALL_VOLUME, R.string.pref_call_volume_title,
        R.string.pref_call_volume_summary, callVolumeLabels, callVolumes, enabled = lowerVolume,
    )

    val steps = stringArrayResource(R.array.pref_volume_inc_values).toList()
    StringChoiceSetting(
        store, SharedPreferencesKeys.SP_VOLUME_INC, Clementine.DefaultVolumeInc, R.string.pref_volume_inc_title,
        R.string.pref_volume_inc_summary, steps.map { "$it%" }, steps,
    )
}

@Composable
private fun LibrarySettings(store: PreferenceStore) {
    SettingsHeading(stringResource(R.string.pref_cat_library))
    val taps = SongTap.entries
    StringChoiceSetting(
        store, SharedPreferencesKeys.SP_SONG_TAP, SongTap.PLAY_FROM_HERE.value, R.string.pref_song_tap,
        R.string.pref_song_tap_summary,
        taps.map { stringResource(it.label) }, taps.map { it.value },
        explanations = taps.map { stringResource(it.explanation) },
    )
    StringChoiceSetting(
        store, SharedPreferencesKeys.SP_LIBRARY_GROUPING, LibraryQuery.DEFAULT_GROUPING, R.string.pref_library_grouping_title,
        R.string.pref_library_grouping_summary,
        listOf(
            R.string.pref_library_grouping_artist, R.string.pref_library_grouping_artist_album,
            R.string.pref_library_grouping_albumartist_album, R.string.pref_library_grouping_artist_year,
            R.string.pref_library_grouping_album, R.string.pref_library_grouping_genre_album,
            R.string.pref_library_grouping_genre_artist_album,
        ).map { stringResource(it) },
        stringArrayResource(R.array.pref_library_grouping_values).toList(),
    )
    StringChoiceSetting(
        store, SharedPreferencesKeys.SP_LIBRARY_SORTING, "ASC", R.string.pref_library_sorting_title,
        R.string.pref_library_sorting_summary,
        listOf(stringResource(R.string.pref_library_sorting_asc), stringResource(R.string.pref_library_sorting_desc)),
        stringArrayResource(R.array.pref_library_sorting_values).toList(),
    )
}

@Composable
private fun DownloadSettings(
    store: PreferenceStore,
    downloadVolumes: List<DownloadVolume>,
    pushServices: PushServiceState?,
    defaultDownloadDir: () -> String,
) {
    SettingsHeading(stringResource(R.string.pref_cat_downloads))
    val networks = DownloadNetwork.entries
    StringChoiceSetting(
        store, SharedPreferencesKeys.SP_DOWNLOAD_NETWORK, DownloadNetwork.chosen(App.getPreferences()).value,
        R.string.pref_dl_network, R.string.pref_dl_network_summary,
        networks.map { stringResource(it.label) }, networks.map { it.value },
    )
    if (BuildConfig.TESTING_FEATURES) {
        val backgroundSync = booleanSetting(
            store, SharedPreferencesKeys.SP_BACKGROUND_SYNC, true, R.string.pref_background_sync,
            R.string.pref_background_sync_summary,
        )
        if (backgroundSync && pushServices?.worthShowing == true) PushServiceSetting(store, pushServices)
    }
    // Android 10 and later save songs to the shared Music collection.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ActionSetting(
            stringResource(R.string.pref_dl_dir), MediaStoreDownloadStorage.BASE_DIR,
            SharedPreferencesKeys.SP_DOWNLOAD_DIR, enabled = false,
        ) {}
        DownloadVolumeSetting(store, downloadVolumes)
    } else {
        val io = LocalFolderDispatcher.current
        // Resolve the external storage path off the UI thread, and disable tapping until ready.
        val defaultDir by produceState<String?>(null, defaultDownloadDir) {
            value = withContext(io) { defaultDownloadDir() }
        }
        val savedDir = store.string(SharedPreferencesKeys.SP_DOWNLOAD_DIR, "")
        val folder = savedDir.ifEmpty { defaultDir.orEmpty() }
        val folderReady = savedDir.isNotEmpty() || defaultDir != null
        var choosing by rememberSaveable { mutableStateOf(false) }
        ActionSetting(
            stringResource(R.string.pref_dl_dir),
            folder,
            SharedPreferencesKeys.SP_DOWNLOAD_DIR,
            enabled = folderReady,
        ) {
            if (folderReady) choosing = true
        }
        if (choosing) {
            DownloadFolderDialog(folder, onDismiss = { choosing = false }) {
                choosing = false
                store.set(SharedPreferencesKeys.SP_DOWNLOAD_DIR, it)
            }
        }
    }
    booleanSetting(
        store, SharedPreferencesKeys.SP_DOWNLOAD_OVERRIDE, false, R.string.pref_dl_override, R.string.pref_dl_override_summary,
    )

    SettingsHeading(stringResource(R.string.pref_dl_cat_folders))
    booleanSetting(
        store, SharedPreferencesKeys.SP_DOWNLOAD_SAVE_OWN_DIR, false, R.string.pref_dl_pl_save_own_dir_title,
        R.string.pref_dl_pl_save_own_dir_summary,
    )
    val artistDir = booleanSetting(
        store, SharedPreferencesKeys.SP_DOWNLOAD_PLAYLIST_CRT_ARTIST_DIR, true, R.string.pref_dl_pl_artist_dir_title,
        R.string.pref_dl_pl_artist_dir_summary,
    )
    booleanSetting(
        store, SharedPreferencesKeys.SP_DOWNLOAD_PLAYLIST_CRT_ALBUM_DIR, true, R.string.pref_dl_pl_album_dir_title,
        R.string.pref_dl_pl_album_dir_summary, enabled = artistDir,
    )
}

/**
 * Which app, or Google, wakes this phone for changes made in Clementine. Only offered when there's a
 * choice, or when Clementine can't use the address the one in use gave.
 */
@Composable
private fun PushServiceSetting(store: PreferenceStore, services: PushServiceState) {
    val current = services.current.orEmpty()
    val name = services.choices.firstOrNull { it.packageName == current }?.name ?: current
    ChoiceSetting(
        stringResource(R.string.pref_push_service),
        stringResource(
            if (services.insecure) R.string.pref_push_service_insecure else R.string.pref_push_service_summary, name),
        SharedPreferencesKeys.SP_PUSH_SERVICE,
        services.choices.map { it.name }, services.choices.map { it.packageName }, current,
    ) { store.set(SharedPreferencesKeys.SP_PUSH_SERVICE, it) }
}

/**
 * Which storage volume downloads go to, such as the phone's own storage or an SD card. Only
 * offered when there is a choice, or when the volume picked has gone, so another can be.
 */
@RequiresApi(Build.VERSION_CODES.Q)
@Composable
private fun DownloadVolumeSetting(store: PreferenceStore, volumes: List<DownloadVolume>) {
    val chosen = store.string(SharedPreferencesKeys.SP_DOWNLOAD_VOLUME, MediaStore.VOLUME_EXTERNAL_PRIMARY)
    if (!offerVolumeChoice(volumes.map { it.name }, chosen)) {
        return
    }
    val summary = volumes.firstOrNull { it.name == chosen }?.description
        ?: stringResource(R.string.pref_dl_volume_unavailable)
    ChoiceSetting(
        stringResource(R.string.pref_dl_volume), summary, SharedPreferencesKeys.SP_DOWNLOAD_VOLUME,
        volumes.map { it.description }, volumes.map { it.name }, chosen,
    ) { store.set(SharedPreferencesKeys.SP_DOWNLOAD_VOLUME, it) }
}

/** Whether to offer the volumes [available] to pick from, with [chosen] picked. */
internal fun offerVolumeChoice(available: List<String>, chosen: String): Boolean =
    available.size > 1 || (available.isNotEmpty() && chosen !in available)

@Composable
private fun ConnectionSettings(store: PreferenceStore) {
    SettingsHeading(stringResource(R.string.pref_cat_connection))
    booleanSetting(store, SharedPreferencesKeys.SP_KEY_AC, true, R.string.pref_autoconnect_title, R.string.pref_autoconnect_summary)

    val port = store.string(SharedPreferencesKeys.SP_KEY_PORT, Clementine.DefaultPort.toString())
    var editing by rememberSaveable { mutableStateOf(false) }
    ActionSetting(
        stringResource(R.string.pref_port_title), stringResource(R.string.pref_port_summary) + " " + port,
        SharedPreferencesKeys.SP_KEY_PORT,
    ) { editing = true }
    if (editing) {
        PortDialog(port, onDismiss = { editing = false }) {
            editing = false
            store.set(SharedPreferencesKeys.SP_KEY_PORT, it)
        }
    }
}

/** Asks for Clementine's port, in the valid TCP port range 1..65535. */
@Composable
private fun PortDialog(port: String, onDismiss: () -> Unit, onPort: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(port) }
    val valid = text.toIntOrNull() in 1..65535
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pref_port_title)) },
        text = {
            OutlinedTextField(
                text,
                onValueChange = { text = it.filter(Char::isDigit).take(5) },
                singleLine = true,
                isError = !valid,
                supportingText = if (valid) null else ({ Text(stringResource(R.string.pref_port_error)) }),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.testTag("portField"),
            )
        },
        confirmButton = {
            TextButton(onClick = { onPort(text) }, enabled = valid, modifier = Modifier.testTag("btnPortOk")) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

@Composable
private fun AdvancedSettings(store: PreferenceStore) {
    SettingsHeading(stringResource(R.string.pref_cat_advanced))
    booleanSetting(store, SharedPreferencesKeys.SP_KEEP_SCREEN_ON, false, R.string.pref_keep_screen_on_title, R.string.pref_keep_screen_on_summary)
    booleanSetting(store, SharedPreferencesKeys.SP_WAKE_LOCK, false, R.string.pref_wake_lock_title, R.string.pref_wake_lock_summary)
    // Offered to Clementine when connecting, so a change applies from the next connection.
    booleanSetting(store, SharedPreferencesKeys.SP_RENDERER, true, R.string.pref_renderer, R.string.pref_renderer_summary)
    val context = LocalContext.current
    ActionSetting(stringResource(R.string.pref_hints_reset), stringResource(R.string.pref_hints_reset_summary), "prefHintsReset") {
        Hints.reset()
        Toast.makeText(context, R.string.pref_hints_reset_done, Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun AboutSettings(actions: SettingsActions) {
    SettingsHeading(stringResource(R.string.pref_cat_about))
    val context = LocalContext.current
    // Cache the PackageManager binder lookup across recompositions.
    val version = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    ActionSetting(
        stringResource(R.string.pref_version_title) + " " + version, stringResource(R.string.pref_version_summary),
        "pref_version",
    ) { actions.onOpenUrl(PROJECT_URL) }
    ActionSetting(
        stringResource(R.string.pref_clementine_title), stringResource(R.string.pref_clementine_summary),
        "pref_clementine_website",
    ) { actions.onOpenUrl(CLEMENTINE_URL) }

    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    ActionSetting(stringResource(R.string.pref_about_title), stringResource(R.string.pref_about_summary), ABOUT) {
        dialog = ABOUT
    }
    ActionSetting(stringResource(R.string.pref_license_title), stringResource(R.string.pref_license_summary), LICENSE) {
        dialog = LICENSE
    }
    ActionSetting(stringResource(R.string.pref_opensource_title), stringResource(R.string.pref_opensource_summary), OPEN_SOURCE) {
        dialog = OPEN_SOURCE
    }
    val close = { dialog = null }
    when (dialog) {
        ABOUT -> AboutDialog(close)
        LICENSE -> LicenseDialog(close)
        OPEN_SOURCE -> OpenSourceDialog(close)
    }
}

/** A setting that's on or off; returns whether it's on. */
@Composable
private fun booleanSetting(
    store: PreferenceStore,
    key: String,
    default: Boolean,
    title: Int,
    summary: Int?,
    enabled: Boolean = true,
): Boolean {
    val checked = store.boolean(key, default)
    SwitchSetting(stringResource(title), summary?.let { stringResource(it) }, key, checked, enabled) {
        store.set(key, it)
    }
    return checked
}

/** What Download over shows for a choice. */
private val DownloadNetwork.label: Int
    get() = when (this) {
        DownloadNetwork.WIFI_ONLY -> R.string.pref_dl_network_wifi_only
        DownloadNetwork.MOBILE_DATA -> R.string.pref_dl_network_mobile_data
        DownloadNetwork.ANY -> R.string.pref_dl_network_any
    }

/** A setting picked from [labels]; [summary] shows the label of the one picked. */
@Composable
private fun StringChoiceSetting(
    store: PreferenceStore,
    key: String,
    default: String,
    title: Int,
    summary: Int,
    labels: List<String>,
    values: List<String>,
    enabled: Boolean = true,
    explanations: List<String> = emptyList(),
) {
    val value = store.string(key, default)
    val label = labels.getOrNull(values.indexOf(value)) ?: value
    ChoiceSetting(
        stringResource(title),
        // The summaries are "%s" or "%1$s" ones, as ListPreference had them.
        stringResource(summary).replace("%1\$s", label).replace("%s", label),
        key, labels, values, value, enabled, explanations,
    ) { store.set(key, it) }
}

private val SongTap.label: Int
    get() = when (this) {
        SongTap.PLAY_FROM_HERE -> R.string.pref_song_tap_phone
        SongTap.PLAY_FROM_HERE_IN_PLAYLIST -> R.string.pref_song_tap_current
        SongTap.ADD -> R.string.pref_song_tap_add
    }

private val SongTap.explanation: Int
    get() = when (this) {
        SongTap.PLAY_FROM_HERE -> R.string.pref_song_tap_phone_summary
        SongTap.PLAY_FROM_HERE_IN_PLAYLIST -> R.string.pref_song_tap_current_summary
        SongTap.ADD -> R.string.pref_song_tap_add_summary
    }

private const val PAUSE = "-1"
private const val DEFAULT_CALL_VOLUME = "20"
private const val PROJECT_URL = "https://github.com/clementine-player/Android-Remote"
private const val CLEMENTINE_URL = "https://www.clementine-player.org/"
private const val ABOUT = "pref_key_about"
private const val LICENSE = "pref_key_license"
private const val OPEN_SOURCE = "pref_key_opensource"

