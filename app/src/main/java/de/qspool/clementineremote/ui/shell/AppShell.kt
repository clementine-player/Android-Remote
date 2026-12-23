package de.qspool.clementineremote.ui.shell

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.qspool.clementineremote.App
import de.qspool.clementineremote.R
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.backend.RemoteRepository
import de.qspool.clementineremote.backend.RemoteRepository.NowPlaying
import de.qspool.clementineremote.backend.pb.ClementineMessageFactory
import de.qspool.clementineremote.backend.sync.RefreshPolicy
import de.qspool.clementineremote.backend.sync.Syncer
import de.qspool.clementineremote.ui.hints.Hint
import de.qspool.clementineremote.ui.hints.HintBox
import de.qspool.clementineremote.ui.downloads.DownloadsScreen
import de.qspool.clementineremote.ui.downloads.DownloadsViewModel
import de.qspool.clementineremote.ui.downloads.KeepSheet
import de.qspool.clementineremote.ui.internet.InternetScreen
import de.qspool.clementineremote.ui.internet.InternetViewModel
import de.qspool.clementineremote.ui.library.LibraryScreen
import de.qspool.clementineremote.ui.library.LibraryViewModel
import de.qspool.clementineremote.ui.player.PlayFromSheet
import de.qspool.clementineremote.ui.player.PlayerActions
import de.qspool.clementineremote.ui.player.PlayerScreen
import de.qspool.clementineremote.ui.player.PlayerViewModel
import de.qspool.clementineremote.ui.player.SongDetailsSheet
import de.qspool.clementineremote.ui.player.rememberSongPosition
import de.qspool.clementineremote.ui.queue.QueueScreen
import de.qspool.clementineremote.ui.queue.QueueViewModel
import de.qspool.clementineremote.ui.search.SearchScreen
import de.qspool.clementineremote.ui.search.SearchViewModel

/** The screens the navigation bar switches between. */
enum class Destination(@StringRes val label: Int, @DrawableRes val icon: Int, val tag: String) {
    QUEUE(R.string.nav_queue, R.drawable.ic_queue_music, "navQueue"),
    LIBRARY(R.string.library_title, R.drawable.ic_library_music, "navLibrary"),
    /** Only when Clementine can be browsed (see [RemoteRepository.browsing]). */
    INTERNET(R.string.internet_title, R.drawable.ic_public, "navInternet"),
    SEARCH(R.string.menu_search, R.drawable.ic_search, "navSearch"),
    DOWNLOADS(R.string.downloads_title, R.drawable.ic_download, "navDownloads"),
}

/**
 * Whether the downloads screen is On this phone, with the music kept on the phone: when Clementine
 * syncs songs to it, or something is kept already.
 */
@Composable
internal fun rememberOnThisPhone(): Boolean {
    val syncing by RemoteRepository.syncing.collectAsStateWithLifecycle()
    val kept by Syncer.kept.collectAsStateWithLifecycle()
    return syncing.supported || kept.isNotEmpty()
}

/** Clementine's computer, as Clementine names it; or else as the network does, or its address. */
@Composable
internal fun rememberClementineHost(): String? {
    val outputs by RemoteRepository.outputs.collectAsStateWithLifecycle()
    val connection by RemoteRepository.connection.collectAsStateWithLifecycle()
    // Key on connection so reconnecting to a different Clementine refreshes the fallback host/IP.
    val address = remember(connection) {
        App.Clementine.hostname?.takeIf { it.isNotBlank() }
            ?: App.getPreferences().getString(SharedPreferencesKeys.SP_KEY_IP, null)?.takeIf { it.isNotBlank() }
    }
    return outputs.computerName ?: address
}

/** Where the app is: the screen shown, and whether the player is open over it. */
class ShellViewModel : ViewModel() {
    var destination by mutableStateOf(Destination.QUEUE)

    var playerOpen by mutableStateOf(false)

    /** Whether it's playing what's on this phone without Clementine, which isn't connected. */
    var offline by mutableStateOf(false)

    /** Kept here because switching tabs unmounts FilterableTopBar and would drop local state. */
    internal var queueFilterOpen by mutableStateOf(false)

    /** Synchronous SnapshotState so TextField doesn't drop keystrokes via async StateFlow. */
    internal var queueFilterText by mutableStateOf("")

    internal var libraryFilterOpen by mutableStateOf(false)

    /** Synchronous SnapshotState so TextField doesn't drop keystrokes via async StateFlow. */
    internal var libraryFilterText by mutableStateOf("")
}

/** What the shell asks of the activity. */
interface ShellActions : ConnectionActions {
    /** Downloads the song playing, its album or its playlist. */
    fun onDownloadSong(what: DownloadWhat)

    /** Connects to Clementine, from playing what's on this phone without it. */
    fun onConnect() {}
}

/**
 * The app once connected: the queue, library, internet services (when Clementine can browse
 * them), search and downloads, switched between with the navigation bar (a rail on wide
 * screens), the connection chip at the top, and the mini player at the bottom, which opens the
 * player full screen. The chip opens the connection sheet; the player opens the song details
 * sheet.
 */
@Composable
fun AppShell(shell: ShellViewModel, actions: ShellActions) {
    val player: PlayerViewModel = viewModel()
    val queue: QueueViewModel = viewModel()
    val nowPlaying by player.nowPlaying.collectAsStateWithLifecycle()
    val onPhone by player.onPhone.collectAsStateWithLifecycle()
    var connectionOpen by rememberSaveable { mutableStateOf(false) }
    // The song details sheet, and whether it shows the lyrics; null while closed.
    var details by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var choosingDownload by rememberSaveable { mutableStateOf(false) }
    var outputsOpen by rememberSaveable { mutableStateOf(false) }
    val outputs by RemoteRepository.outputs.collectAsStateWithLifecycle()
    var playFromOpen by rememberSaveable { mutableStateOf(false) }
    val choices by player.choices.collectAsStateWithLifecycle()
    val browsing by RemoteRepository.browsing.collectAsStateWithLifecycle()
    val onThisPhone = rememberOnThisPhone()
    val tablet = isTablet()
    val context = LocalContext.current
    // A Clementine that can't be browsed (or offline playback) has no Internet screen: go to Queue.
    val showInternet = !shell.offline && browsing.supported
    LaunchedEffect(showInternet) {
        if (!showInternet && shell.destination == Destination.INTERNET) {
            shell.destination = Destination.QUEUE
        }
    }

    val layout = NavigationSuiteScaffoldDefaults.calculateFromAdaptiveInfo(currentWindowAdaptiveInfoV2())
    Box(Modifier.fillMaxSize()) {
        NavigationSuiteScaffold(
            layoutType = layout,
            navigationSuiteItems = {
                Destination.entries.filter { it != Destination.INTERNET || showInternet }.forEach { destination ->
                    item(
                        selected = shell.destination == destination,
                        onClick = { shell.destination = destination },
                        icon = {
                            val icon = when {
                                destination != Destination.DOWNLOADS || !onThisPhone -> destination.icon
                                tablet -> R.drawable.ic_tablet
                                else -> R.drawable.ic_smartphone
                            }
                            Icon(painterResource(icon), contentDescription = null)
                        },
                        label = {
                            // One line under the icon: a label that wraps pushes its icon up, out of line.
                            Text(
                                stringResource(
                                    when {
                                        destination != Destination.DOWNLOADS || !onThisPhone -> destination.label
                                        tablet -> R.string.sync_on_tablet_tab
                                        else -> R.string.sync_on_phone_tab
                                    },
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        },
                        modifier = Modifier.testTag(destination.tag),
                    )
                }
            },
        ) {
            // The navigation bar keeps clear of the system's bar below it; a rail doesn't.
            val sides = if (layout == NavigationSuiteType.NavigationBar) {
                WindowInsetsSides.Top + WindowInsetsSides.Horizontal
            } else {
                WindowInsetsSides.Top + WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
            }
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(sides))) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Destinations(
                        shell,
                        onConnection = { if (shell.offline) actions.onConnect() else connectionOpen = true },
                        onSettings = actions::onSettings,
                        onConnect = actions::onConnect,
                    )
                }
                // Clementine's song, or the phone's while songs kept on it play.
                if (nowPlaying.song != null && (!shell.offline || onPhone)) {
                    MiniPlayer(
                        nowPlaying,
                        onOpen = { shell.playerOpen = true },
                        onPlayPause = player::playPause,
                        onNext = player::next,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                        outputs = if (onPhone) RemoteRepository.Outputs() else outputs,
                        onOutputs = { outputsOpen = true },
                        // On the phone, Play from takes the output button's place.
                        onPlayFrom = if (onPhone && choices != null) {
                            { playFromOpen = true }
                        } else {
                            null
                        },
                        // Only while it's in sight, with nothing over it.
                        hints = !shell.playerOpen && !connectionOpen && !outputsOpen && !playFromOpen &&
                            details == null && !choosingDownload,
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = shell.playerOpen,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
        ) {
            BackHandler { shell.playerOpen = false }
            Surface(Modifier.fillMaxSize()) {
                PlayerScreen(
                    object : PlayerActions {
                        override fun onCollapse() {
                            shell.playerOpen = false
                        }

                        override fun onDetails(lyrics: Boolean) {
                            details = lyrics
                        }

                        override fun onQueue() {
                            // The phone plays from what's kept on it, not Clementine's queue.
                            if (onPhone) {
                                shell.destination = Destination.DOWNLOADS
                            } else {
                                queue.showPlaying()
                                shell.destination = Destination.QUEUE
                            }
                            shell.playerOpen = false
                        }

                        override fun onOutputs() {
                            outputsOpen = true
                        }

                        override fun onPlayFrom() {
                            playFromOpen = true
                        }

                        override fun onDownload() {
                            // Only songs in Clementine's library can be downloaded, not streams.
                            val song = nowPlaying.song
                            val problem = when {
                                song == null -> R.string.player_nosong
                                !song.isLocal -> R.string.player_song_is_stream
                                else -> null
                            }
                            if (problem == null) {
                                choosingDownload = true
                            } else {
                                Toast.makeText(context, problem, Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    player,
                )
            }
        }
    }

    // Close details when switching to phone playback, which has no remote lyrics or rating.
    LaunchedEffect(onPhone) {
        if (onPhone) details = null
    }
    details?.takeIf { !onPhone }?.let { lyrics ->
        SongDetailsSheet(showLyrics = lyrics, onDismiss = { details = null }, viewModel = player)
    }
    if (connectionOpen) {
        ConnectionSheet(actions, onDismiss = { connectionOpen = false })
    }
    if (outputsOpen) {
        OutputSheet(
            outputs,
            onOutput = { RemoteRepository.send(ClementineMessageFactory.buildSetOutput(it)) },
            onDismiss = { outputsOpen = false },
        )
    }
    // Closed when there's nothing to choose between any more, such as when Clementine disconnects.
    LaunchedEffect(choices == null) {
        if (choices == null) playFromOpen = false
    }
    choices?.takeIf { playFromOpen }?.let {
        PlayFromSheet(it, rememberClementineHost(), onPlayFrom = player::playFrom, onDismiss = { playFromOpen = false })
    }
    if (choosingDownload) {
        DownloadChooser(
            onChoose = {
                choosingDownload = false
                actions.onDownloadSong(it)
            },
            onDismiss = { choosingDownload = false },
        )
    }
}

/** The screen [ShellViewModel.destination] names, with its top bar; back goes up, then home. */
@Composable
private fun Destinations(
    shell: ShellViewModel,
    onConnection: () -> Unit,
    onSettings: () -> Unit,
    onConnect: () -> Unit,
) {
    val queue: QueueViewModel = viewModel()
    val library: LibraryViewModel = viewModel()
    val search: SearchViewModel = viewModel()
    val downloads: DownloadsViewModel = viewModel()
    val internet: InternetViewModel = viewModel()
    val libraryState by library.state.collectAsStateWithLifecycle()
    val internetState by internet.state.collectAsStateWithLifecycle()
    val host = rememberClementineHost()

    if (shell.offline) {
        // Without Clementine: what's on this phone, and how to connect; back goes there, then out.
        BackHandler(shell.destination != Destination.DOWNLOADS) { shell.destination = Destination.DOWNLOADS }
        Column(Modifier.fillMaxSize()) {
            TopBar(host, onConnection, onSettings)
            NotReachableBanner(onConnect)
            if (shell.destination == Destination.DOWNLOADS) {
                DownloadsScreen(downloads)
            } else {
                NotReachable(onConnect)
            }
        }
        return
    }

    // Back leaves search results, then the screen, for the queue.
    BackHandler(shell.destination != Destination.QUEUE) { shell.destination = Destination.QUEUE }
    BackHandler(shell.destination == Destination.LIBRARY && libraryState.levels.size > 1) { library.back() }
    BackHandler(shell.destination == Destination.INTERNET && internetState.levels.size > 1) { internet.back() }

    Column(Modifier.fillMaxSize()) {
        when (shell.destination) {
            Destination.QUEUE -> {
                // Fetch the songs of playlists not downloaded yet.
                LifecycleResumeEffect(queue) {
                    queue.load()
                    onPauseOrDispose {}
                }
                var clearing by rememberSaveable { mutableStateOf(false) }
                var keeping by rememberSaveable { mutableStateOf(false) }
                val syncFrom by queue.syncFrom.collectAsStateWithLifecycle()
                val queueState by queue.state.collectAsStateWithLifecycle()
                FilterableTopBar(
                    host,
                    onConnection,
                    onSettings,
                    text = shell.queueFilterText,
                    open = shell.queueFilterOpen,
                    onOpenChange = { shell.queueFilterOpen = it },
                    onFilter = {
                        shell.queueFilterText = it
                        queue.setFilter(it)
                    },
                ) {
                    Box {
                        var open by remember { mutableStateOf(false) }
                        IconButton(onClick = { open = true }, modifier = Modifier.testTag("btnQueueMore")) {
                            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.shell_more))
                        }
                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_download_playlist)) },
                                onClick = {
                                    open = false
                                    queue.downloadPlaylist()
                                },
                            )
                            if (syncFrom.available && queueState.shown != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.sync_keep)) },
                                    onClick = {
                                        open = false
                                        keeping = true
                                    },
                                    modifier = Modifier.testTag("btnQueueKeep"),
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.playlist_clear)) },
                                onClick = {
                                    open = false
                                    clearing = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.playlist_close)) },
                                onClick = {
                                    open = false
                                    queue.closePlaylist()
                                },
                            )
                        }
                    }
                }
                QueueScreen(queue)
                val shown = queueState.shown
                if (keeping && shown != null) {
                    val context = LocalContext.current
                    val resources = LocalResources.current
                    KeepSheet(
                        shown.name,
                        // Playlists change: kept up to date, unless asked.
                        RefreshPolicy.ON_CONNECT,
                        onKeep = { policy ->
                            queue.keepPlaylist(policy)?.let { name ->
                                Toast.makeText(context, resources.getString(R.string.sync_keeping, name), Toast.LENGTH_LONG).show()
                            }
                        },
                        onDismiss = { keeping = false },
                    )
                }
                if (clearing) {
                    AlertDialog(
                        onDismissRequest = { clearing = false },
                        title = { Text(stringResource(R.string.playlist_clear)) },
                        text = { Text(stringResource(R.string.playlist_clear_content)) },
                        dismissButton = {
                            TextButton(onClick = { clearing = false }) { Text(stringResource(R.string.dialog_cancel)) }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                clearing = false
                                queue.clearPlaylist()
                            }) { Text(stringResource(R.string.playlist_clear_confirm)) }
                        },
                    )
                }
            }
            Destination.LIBRARY -> {
                // Sync the library, also once connected again.
                val connection by RemoteRepository.connection.collectAsStateWithLifecycle()
                LifecycleResumeEffect(library, connection) {
                    library.onShown()
                    onPauseOrDispose {}
                }
                FilterableTopBar(
                    host,
                    onConnection,
                    onSettings,
                    text = shell.libraryFilterText,
                    open = shell.libraryFilterOpen,
                    onOpenChange = { shell.libraryFilterOpen = it },
                    onFilter = {
                        shell.libraryFilterText = it
                        library.setFilter(it)
                    },
                )
                LibraryScreen(library)
            }
            Destination.INTERNET -> {
                // Ask for the level shown again, so Clementine keeps it up to date.
                LifecycleResumeEffect(internet) {
                    internet.refresh()
                    onPauseOrDispose {}
                }
                TopBar(host, onConnection, onSettings)
                InternetScreen(internet)
            }
            Destination.SEARCH -> {
                TopBar(host, onConnection, onSettings)
                SearchScreen(search)
            }
            Destination.DOWNLOADS -> {
                TopBar(host, onConnection, onSettings)
                DownloadsScreen(downloads)
            }
        }
    }
}

/** Says Clementine isn't connected, so what's on this phone plays, with Connect. */
@Composable
private fun NotReachableBanner(onConnect: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp).testTag("notReachable"),
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_computer),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(stringResource(R.string.sync_not_reachable), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.sync_playing_on_phone),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onConnect, modifier = Modifier.testTag("btnNotReachableConnect")) {
                Text(stringResource(R.string.connectdialog_connect))
            }
        }
    }
}

/** A screen that needs Clementine, without it: says so, with Connect. */
@Composable
private fun NotReachable(onConnect: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            painterResource(R.drawable.ic_computer),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp),
        )
        Text(
            stringResource(R.string.sync_not_reachable),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        TextButton(onClick = onConnect) { Text(stringResource(R.string.connectdialog_connect)) }
    }
}

/**
 * The top bar: the connection chip and the settings at the start, where every screen has them in
 * the same place, and the screen's actions at the end.
 */
@Composable
private fun TopBar(
    host: String?,
    onConnection: () -> Unit,
    onSettings: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().height(64.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Shrinks for a long host name, rather than pushing the buttons off.
        ConnectionChip(host, onConnection, Modifier.weight(1f, fill = false))
        IconButton(onClick = onSettings, modifier = Modifier.testTag("btnTopSettings")) {
            Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.menu_settings))
        }
        Spacer(Modifier.weight(1f))
        actions()
    }
}

/**
 * A top bar with a search button that turns it into a field, which filters what the screen
 * shows ([onFilter]); closing it shows everything again.
 */
@Composable
private fun FilterableTopBar(
    host: String?,
    onConnection: () -> Unit,
    onSettings: () -> Unit,
    text: String,
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    onFilter: (String) -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    // Keep the bar open while ViewModel filter text is non-empty so users can always clear it.
    val active = open || text.isNotEmpty()
    fun close() {
        onOpenChange(false)
        onFilter("")
    }
    BackHandler(active) { close() }
    if (!active) {
        TopBar(host, onConnection, onSettings) {
            IconButton(onClick = { onOpenChange(true) }, modifier = Modifier.testTag("btnFilter")) {
                Icon(painterResource(R.drawable.ic_search), stringResource(R.string.menu_search))
            }
            actions()
        }
    } else {
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextField(
                value = text,
                onValueChange = onFilter,
                placeholder = { Text(stringResource(R.string.playlist_search_hint)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.weight(1f).testTag("filterField"),
            )
            IconButton(onClick = ::close, modifier = Modifier.testTag("btnFilterClose")) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.shell_search_close))
            }
        }
    }
}

/** The Clementine connected to, with a padlock while the connection is encrypted; opens the connection sheet. */
@Composable
internal fun ConnectionChip(host: String?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val name = host ?: stringResource(R.string.fragment_title_connection)
    val encryption by RemoteRepository.encryption.collectAsStateWithLifecycle()
    val encrypted = encryption == RemoteRepository.Encryption.ENCRYPTED
    val description = stringResource(
        if (encrypted) R.string.shell_connected_to_encrypted else R.string.shell_connected_to, name)
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.height(32.dp).semantics { contentDescription = description }.testTag("connectionChip"),
    ) {
        Row(
            Modifier.padding(start = 10.dp, end = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_computer),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                name,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (encrypted) {
                Icon(
                    painterResource(R.drawable.ic_lock),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp).testTag("chipLock"),
                )
            }
        }
    }
}

/**
 * The song playing, above the navigation bar: opens the player, chooses where Clementine plays
 * (when it can play elsewhere), plays or pauses, skips.
 */
@Composable
internal fun MiniPlayer(
    nowPlaying: NowPlaying,
    onOpen: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    outputs: RemoteRepository.Outputs = RemoteRepository.Outputs(),
    onOutputs: () -> Unit = {},
    /** Chooses where the app plays from, while it plays from this phone; null otherwise. */
    onPlayFrom: (() -> Unit)? = null,
    /** Whether its hints may show: false while something covers it. */
    hints: Boolean = true,
) {
    val song = nowPlaying.song ?: return
    val openLabel = stringResource(R.string.shell_open_player, song.title.orEmpty())
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth().height(64.dp),
    ) {
        Box {
            Row(
                Modifier.fillMaxSize().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).fillMaxHeight()
                        .clickable(onClickLabel = openLabel, onClick = onOpen)
                        .testTag("miniPlayer"),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val art = remember(song.artData) { song.artData?.let { song.art.asImageBitmap() } }
                    Box(
                        Modifier.size(48.dp).clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (art == null) {
                            Icon(
                                painterResource(R.drawable.ic_music_note),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Image(art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            song.title.orEmpty(),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("miniTitle"),
                        )
                        Text(
                            song.artist.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (onPlayFrom != null) {
                    IconButton(onClick = onPlayFrom, modifier = Modifier.testTag("btnPlayFrom")) {
                        Icon(
                            painterResource(if (isTablet()) R.drawable.ic_tablet else R.drawable.ic_smartphone),
                            stringResource(R.string.sync_play_from),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (outputs.switchable) {
                    HintBox(
                        Hint.OUTPUTS,
                        stringResource(R.string.hint_outputs_title),
                        stringResource(R.string.hint_outputs),
                        icon = R.drawable.ic_devices,
                        enabled = hints,
                    ) {
                        OutputButton(outputs, onOutputs)
                    }
                }
                Surface(
                    onClick = onPlayPause,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.size(width = 56.dp, height = 48.dp).testTag("miniPlayPause"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(if (nowPlaying.isPlaying) R.drawable.ic_player_pause else R.drawable.ic_player_play),
                            contentDescription = stringResource(
                                if (nowPlaying.isPlaying) R.string.notification_pause else R.string.notification_play),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                IconButton(onClick = onNext, modifier = Modifier.testTag("miniNext")) {
                    Icon(painterResource(R.drawable.ic_player_next), stringResource(R.string.notification_next))
                }
            }
            val length = song.length
            if (length > 0) {
                // Only attach the frame-rate position clock when a known length renders the bar.
                val position = rememberSongPosition(nowPlaying)
                // Only a glance at the position, which the player shows with its seek bar: kept out
                // of accessibility, where its node would stand over the play/pause button.
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .padding(horizontal = 16.dp).height(3.dp)
                        .clearAndSetSemantics {},
                ) {
                    LinearProgressIndicator(
                        progress = { (position.seconds / length).coerceIn(0f, 1f) },
                        drawStopIndicator = {},
                        gapSize = 0.dp,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}
