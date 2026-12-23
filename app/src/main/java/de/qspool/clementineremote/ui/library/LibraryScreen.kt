package de.qspool.clementineremote.ui.library

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.qspool.clementineremote.R
import de.qspool.clementineremote.backend.AddAction
import de.qspool.clementineremote.backend.database.SongSelectItem
import de.qspool.clementineremote.backend.elements.DownloaderResult
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SmartPlaylist
import de.qspool.clementineremote.backend.sync.RefreshPolicy
import de.qspool.clementineremote.ui.browse.AddMenu
import de.qspool.clementineremote.ui.browse.ArtistHeaderImage
import de.qspool.clementineremote.ui.browse.BrowseItems
import de.qspool.clementineremote.ui.browse.BrowseLevel
import de.qspool.clementineremote.ui.browse.BrowseSelectionBar
import de.qspool.clementineremote.ui.browse.BrowseTile
import de.qspool.clementineremote.ui.browse.ItemKind
import de.qspool.clementineremote.ui.browse.LibraryLists
import de.qspool.clementineremote.ui.browse.LocalArtistImages
import de.qspool.clementineremote.ui.browse.OpenedActions
import de.qspool.clementineremote.ui.browse.artistName
import de.qspool.clementineremote.ui.browse.rememberLevelListState
import de.qspool.clementineremote.ui.browse.toggle
import de.qspool.clementineremote.ui.downloads.KeepSheet
import de.qspool.clementineremote.ui.search.SearchResultsContent
import de.qspool.clementineremote.ui.search.SearchSection

/**
 * The library: Clementine's library, browsed level by level (artists, then their songs by album).
 * Tapping a song plays it and those after it, or adds it to the playlist, as
 * [de.qspool.clementineremote.backend.SongTap] says; a long press offers the other ways to put an
 * item on the playlist, keeping artists and albums on this phone, and selecting items to add or download.
 * Searching it shows what matched in sections, as the Search screen does. Opening it
 * downloads the library from Clementine, and pulling down does again.
 */
@Composable
fun LibraryScreen(viewModel: LibraryViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val canPlayNext by viewModel.canPlayNext.collectAsStateWithLifecycle()
    val syncFrom by viewModel.syncFrom.collectAsStateWithLifecycle()
    val smartPlaylists by viewModel.smartPlaylists.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    // The item Keep on this phone was chosen for, while the sheet asks how.
    var keeping by remember { mutableStateOf<SongSelectItem?>(null) }
    var keepingSmart by remember { mutableStateOf<SmartPlaylist?>(null) }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            val text = when (message) {
                is LibraryViewModel.Message.Added ->
                    resources.getQuantityString(R.plurals.songs_added, message.count, message.count)
                is LibraryViewModel.Message.SyncFailed ->
                    resources.getString(R.string.library_sync_error) + ": " +
                        message.reason.getMessage(context)
                is LibraryViewModel.Message.Kept -> resources.getString(R.string.sync_keeping, message.title)
                is LibraryViewModel.Message.SmartPlaylistAdded -> resources.getString(message.text)
            }
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        }
    }
    LibraryLists {
        LibraryContent(
            state,
            onOpen = viewModel::open,
            onBack = { viewModel.back() },
            onSyncLibrary = viewModel::sync,
            onAdd = viewModel::addToPlaylist,
            onDownload = viewModel::downloadSongs,
            results = ResultActions(
                onOpen = viewModel::openResult,
                onSeeAll = viewModel::seeAll,
                onBack = { viewModel.backInResults() },
                onPlay = viewModel::playAllResults,
                onAdd = viewModel::addResults,
                onDownload = viewModel::downloadResults,
            ),
            canPlayNext = canPlayNext,
            canKeep = { syncFrom.available && viewModel.canKeep(it) },
            onKeep = { keeping = it },
            smartPlaylists = smartPlaylists,
            onPlaySmartPlaylist = viewModel::play,
            onPlay = viewModel::playAll,
            onKeepSmartPlaylist = if (syncFrom.available) ({ keepingSmart = it }) else null,
        )
    }
    keeping?.let { item ->
        KeepSheet(
            item.listTitle,
            // Albums and artists change rarely: kept as they are, unless asked.
            RefreshPolicy.NEVER,
            onKeep = { viewModel.keep(item, it) },
            onDismiss = { keeping = null },
        )
    }
    keepingSmart?.let { smartPlaylist ->
        KeepSheet(
            smartPlaylist.name,
            // Made again each time, so it follows what it picks, such as songs added lately.
            RefreshPolicy.ON_CONNECT,
            onKeep = { viewModel.keep(smartPlaylist, it) },
            onDismiss = { keepingSmart = null },
        )
    }
}

/** What's done with the library's search results. */
internal class ResultActions(
    val onOpen: (SongSelectItem) -> Unit = {},
    val onSeeAll: (SearchSection) -> Unit = {},
    val onBack: () -> Unit = {},
    val onPlay: (SongSelectItem) -> Unit = {},
    val onAdd: (List<SongSelectItem>, AddAction) -> Unit = { _, _ -> },
    val onDownload: (List<SongSelectItem>) -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryContent(
    state: LibraryState,
    onOpen: (SongSelectItem) -> Unit,
    onBack: () -> Unit,
    onSyncLibrary: () -> Unit,
    onAdd: (List<SongSelectItem>, AddAction) -> Unit,
    onDownload: (List<SongSelectItem>) -> Unit,
    modifier: Modifier = Modifier,
    results: ResultActions = ResultActions(),
    canPlayNext: Boolean = false,
    canKeep: (SongSelectItem) -> Boolean = { false },
    onKeep: (SongSelectItem) -> Unit = {},
    /** Clementine's smart playlists, shown at the top to play, and keep on this phone. */
    smartPlaylists: List<SmartPlaylist> = emptyList(),
    onPlaySmartPlaylist: (SmartPlaylist, AddAction) -> Unit = { _, _ -> },
    onKeepSmartPlaylist: ((SmartPlaylist) -> Unit)? = null,
    /** Plays all of an opened item. */
    onPlay: (SongSelectItem) -> Unit = {},
) {
    val shown = state.shown
    // Whether the smart playlists are listed, as the folder holding them is opened.
    var smartPlaylistsOpen by rememberSaveable { mutableStateOf(false) }
    val search = state.search
    // Selected items, by their position in the level shown; preserved across rotation and cleared
    // when another level shows or a refresh removes all selected rows (preventing "0 selected").
    var selection by rememberSaveable(
        state.levels.size,
        shown?.opened?.url,
        shown?.opened?.listTitle,
        stateSaver = LibrarySelectionSaver,
    ) { mutableStateOf(emptySet()) }
    // Held here, so a level keeps its place while another branch shows (no results, say).
    val listState = rememberLevelListState(state.levels.size)
    val selected = shown?.items?.filterIndexed { index, _ -> index in selection }.orEmpty()
    LaunchedEffect(selected.isEmpty(), selection.isEmpty()) {
        if (selection.isNotEmpty() && selected.isEmpty()) {
            selection = emptySet()
        }
    }
    val artistImages = LocalArtistImages.current
    val libraryArtists = remember(search, shown) {
        if (search == null && shown != null && shown.kind == ItemKind.ARTIST) {
            shown.items.map(::artistName).filter { it.isNotEmpty() }
        } else {
            emptyList()
        }
    }
    LaunchedEffect(artistImages, libraryArtists) {
        artistImages.setBackgroundArtists(libraryArtists)
    }
    DisposableEffect(artistImages) {
        onDispose { artistImages.setBackgroundArtists(emptyList()) }
    }

    Column(modifier.fillMaxSize()) {
        Progress(state.status)
        when {
            search != null -> if (search.pages.isEmpty()) Top(null)
            selected.isNotEmpty() -> BrowseSelectionBar(
                count = selected.size,
                onClear = { selection = emptySet() },
                onAdd = {
                    onAdd(selected, AddAction.APPEND)
                    selection = emptySet()
                },
                onDownload = {
                    onDownload(selected)
                    selection = emptySet()
                },
                tag = "library",
            )
            shown?.opened != null -> Opened(shown, onBack, onPlay, onAdd, onDownload)
            else -> Top(shown)
        }

        PullToRefreshBox(
            // Progress shows above, so the pull only starts the sync.
            isRefreshing = false,
            onRefresh = onSyncLibrary,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("libraryRefresh"),
        ) {
            if (state.status is LibraryStatus.Failed) {
                Failed(state.status.reason)
            } else if (search != null && search.sections.isEmpty && search.pages.isEmpty()) {
                NoResults()
            } else if (search != null) {
                SearchResultsContent(
                    search,
                    icon = { null },
                    onOpen = results.onOpen,
                    onSeeAll = results.onSeeAll,
                    onBack = results.onBack,
                    onPlay = results.onPlay,
                    onAdd = results.onAdd,
                    onDownload = results.onDownload,
                    tag = "library",
                    canPlayNext = canPlayNext,
                )
            } else if (shown != null) {
                BrowseItems(
                    shown,
                    selection,
                    onClick = { index, item ->
                        if (selected.isEmpty()) {
                            onOpen(item)
                        } else {
                            selection = selection.toggle(setOf(index))
                        }
                    },
                    onToggle = { selection = selection.toggle(it) },
                    onAdd = { item, action -> onAdd(listOf(item), action) },
                    canPlayNext = canPlayNext,
                    tag = "library",
                    listState = listState,
                    canKeep = canKeep,
                    onKeep = onKeep,
                    onDownload = { onDownload(listOf(it)) },
                    header = {
                        if (shown.opened == null && selected.isEmpty()) {
                            smartPlaylists(
                                smartPlaylists,
                                open = smartPlaylistsOpen,
                                onOpen = { smartPlaylistsOpen = it },
                                canPlayNext = canPlayNext,
                                onPlay = onPlaySmartPlaylist,
                                onKeep = onKeepSmartPlaylist,
                            )
                        }
                    },
                )
            }
        }
    }
}

private val LibrarySelectionSaver = listSaver<Set<Int>, Int>(
    save = { it.toList() },
    restore = { it.toSet() },
)

/**
 * Clementine's smart playlists, as a folder at the top of the library, as Clementine shows them:
 * opened, it lists them. Tapping one plays it, or adds it if Clementine is playing, as tapping a
 * song does; a long press offers the other ways to put it on the playlist and, with [onKeep],
 * keeping it on this phone.
 */
private fun LazyListScope.smartPlaylists(
    smartPlaylists: List<SmartPlaylist>,
    open: Boolean,
    onOpen: (Boolean) -> Unit,
    canPlayNext: Boolean,
    onPlay: (SmartPlaylist, AddAction) -> Unit,
    onKeep: ((SmartPlaylist) -> Unit)?,
) {
    if (smartPlaylists.isEmpty()) {
        return
    }
    item(key = "smartPlaylists") {
        ListItem(
            headlineContent = { Text(stringResource(R.string.library_smart_playlists)) },
            supportingContent = {
                Text(pluralStringResource(R.plurals.number_items, smartPlaylists.size, smartPlaylists.size))
            },
            leadingContent = { BrowseTile(R.drawable.ic_auto_awesome, playable = false) },
            trailingContent = {
                Icon(
                    painterResource(R.drawable.ic_expand_more),
                    contentDescription = null,
                    modifier = Modifier.rotate(if (open) 180f else 0f),
                )
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier
                .clickable { onOpen(!open) }
                .testTag("librarySmartPlaylists"),
        )
    }
    if (open) {
        items(smartPlaylists, key = { "smart/${it.id}" }) { smartPlaylist ->
            SmartPlaylistRow(smartPlaylist, canPlayNext, onPlay, onKeep)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SmartPlaylistRow(
    smartPlaylist: SmartPlaylist,
    canPlayNext: Boolean,
    onPlay: (SmartPlaylist, AddAction) -> Unit,
    onKeep: ((SmartPlaylist) -> Unit)?,
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        ListItem(
            headlineContent = { Text(smartPlaylist.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = { BrowseTile(R.drawable.ic_auto_awesome, playable = false) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier
                .padding(start = 16.dp)
                .combinedClickable(
                    onClick = { onPlay(smartPlaylist, AddAction.PLAY_IF_STOPPED) },
                    onLongClickLabel = stringResource(R.string.shell_more),
                    onLongClick = { menu = true },
                )
                .testTag("librarySmartPlaylist"),
        )
        AddMenu(
            menu,
            onDismiss = { menu = false },
            canPlayNext = canPlayNext,
            onAdd = { onPlay(smartPlaylist, it) },
            onKeep = onKeep?.let { keep -> { keep(smartPlaylist) } },
            // Clementine puts a smart playlist on the playlist, or makes it dynamic: it can't
            // queue one, or open it in a new playlist.
            actions = SMART_PLAYLIST_ACTIONS,
        )
    }
}

private val SMART_PLAYLIST_ACTIONS = setOf(AddAction.PLAY_NOW, AddAction.PLAY_NEXT, AddAction.APPEND, AddAction.REPLACE)

@Composable
private fun Progress(status: LibraryStatus) {
    val text = when (status) {
        is LibraryStatus.Syncing -> R.string.library_syncing
        LibraryStatus.Optimizing -> R.string.library_optimize
        else -> return
    }
    Column(Modifier.fillMaxWidth().testTag("libraryProgress")) {
        if (status is LibraryStatus.Syncing && status.total > 0) {
            LinearProgressIndicator(
                progress = { (status.bytes.toFloat() / status.total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        Text(
            stringResource(text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun Top(shown: BrowseLevel?) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp)) {
        Text(
            stringResource(R.string.library_title),
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        if (shown != null) {
            Text(
                pluralStringResource(R.plurals.number_items, shown.items.size, shown.items.size),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The header of an opened item, such as an album: its name, what's in it, and what to do with it all. */
@Composable
private fun Opened(
    shown: BrowseLevel,
    onBack: () -> Unit,
    onPlay: (SongSelectItem) -> Unit,
    onAdd: (List<SongSelectItem>, AddAction) -> Unit,
    onDownload: (List<SongSelectItem>) -> Unit,
) {
    val opened = shown.opened ?: return
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, end = 16.dp)) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("libraryBack")) {
                Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.library_back))
            }
            if (shown.openedKind == ItemKind.ARTIST) {
                ArtistHeaderImage(artistName(opened))
            }
            Column(Modifier.weight(1f).padding(start = 4.dp, top = 8.dp, bottom = 8.dp)) {
                Text(
                    opened.listTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() }.testTag("libraryTitle"),
                )
                Text(
                    pluralStringResource(R.plurals.number_items, shown.items.size, shown.items.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        OpenedActions(
            onPlay = { onPlay(opened) },
            onAdd = { onAdd(listOf(opened), AddAction.APPEND) },
            onDownload = { onDownload(listOf(opened)) },
            tag = "library",
        )
    }
}

/** The library couldn't be synced, and isn't on this phone. Scrollable, so pulling down tries again. */
@Composable
private fun Failed(reason: DownloaderResult) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp).testTag("libraryFailed"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            painterResource(R.drawable.ic_album),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp).size(48.dp),
        )
        Text(
            stringResource(R.string.library_download_failed),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        for (text in listOf(reason.getMessage(LocalContext.current), stringResource(R.string.library_pull_to_retry))) {
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Nothing in the library matches the search. Scrollable, so pulling down still works. */
@Composable
private fun NoResults() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp)) {
        Text(
            stringResource(R.string.library_no_search_results),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("libraryNoResults"),
        )
    }
}
