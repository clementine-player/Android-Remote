package de.qspool.clementineremote.ui.library

import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.qspool.clementineremote.App
import de.qspool.clementineremote.R
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.backend.AddAction
import de.qspool.clementineremote.backend.Clementine
import de.qspool.clementineremote.backend.ClementineLibraryDownloader
import de.qspool.clementineremote.backend.PhonePlaylist
import de.qspool.clementineremote.backend.RemoteRepository
import de.qspool.clementineremote.backend.SongTap
import de.qspool.clementineremote.backend.database.DynamicSongQuery
import de.qspool.clementineremote.backend.database.SongSelectItem
import de.qspool.clementineremote.backend.downloader.DownloadManager
import de.qspool.clementineremote.backend.elements.DownloaderResult
import de.qspool.clementineremote.backend.library.LibraryDatabaseHelper
import de.qspool.clementineremote.backend.library.LibraryQuery
import de.qspool.clementineremote.backend.library.LibrarySearchQuery
import de.qspool.clementineremote.backend.listener.OnLibraryDownloadListener
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineMessageFactory
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.BrowseAddAction
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.BrowseAddResult
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.DownloadItem
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestInsertUrls
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestSmartPlaylistAdd
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseSmartPlaylistAdd
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SmartPlaylist
import de.qspool.clementineremote.backend.sync.RefreshPolicy
import de.qspool.clementineremote.backend.sync.SyncRule
import de.qspool.clementineremote.backend.sync.SyncSources
import de.qspool.clementineremote.backend.sync.Syncer
import de.qspool.clementineremote.ui.browse.BrowseLevel
import de.qspool.clementineremote.ui.browse.ItemKind
import de.qspool.clementineremote.ui.browse.SongBrowser
import de.qspool.clementineremote.ui.search.SearchCandidate
import de.qspool.clementineremote.ui.search.SearchPage
import de.qspool.clementineremote.ui.search.SearchResults
import de.qspool.clementineremote.ui.search.SearchSection
import de.qspool.clementineremote.ui.search.SearchSections
import de.qspool.clementineremote.ui.search.librarySearchCandidates
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the library is. */
sealed interface LibraryStatus {
    /** Not on this phone yet. */
    data object Missing : LibraryStatus

    /** Not on this phone, because syncing it failed, for [reason]. */
    data class Failed(val reason: DownloaderResult) : LibraryStatus

    /**
     * Syncing from Clementine: bytes so far of the total, when known. The library already on
     * the phone, if any, can be browsed meanwhile.
     */
    data class Syncing(val bytes: Long, val total: Int) : LibraryStatus

    /** Received, and being indexed for searching. */
    data object Optimizing : LibraryStatus

    data object Ready : LibraryStatus
}

data class LibraryState(
    val status: LibraryStatus = LibraryStatus.Missing,
    /** The levels opened, from the top down; the last is shown. */
    val levels: List<BrowseLevel> = emptyList(),
    /** What's searched for; empty when not searching. */
    val filter: String = "",
    /** While searching, what was found, and the pages opened from it. */
    val search: SearchResults? = null,
) {
    val shown: BrowseLevel? get() = levels.lastOrNull()
}

/**
 * The library Clementine sends, browsed level by level as its grouping setting says (artist,
 * album, song by default). Searching it shows what matched in sections, as the Search screen
 * shows Clementine's results. The database is queried off the main thread. The library itself is
 * synced from Clementine when its screen opens, and again on request.
 */
class LibraryViewModel(
    private val send: (ClementineMessage) -> Unit = RemoteRepository::send,
    private val newQuery: () -> DynamicSongQuery = { LibraryQuery(App.getApp()) },
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Starts syncing the library from Clementine, telling [OnLibraryDownloadListener] how it goes. */
    private val startSync: (OnLibraryDownloadListener) -> ClementineLibraryDownloader? = { listener ->
        ClementineLibraryDownloader(App.getApp()).apply {
            addOnLibraryDownloadListener(listener)
            startDownload(ClementineMessage.getMessage(MsgType.GET_LIBRARY))
        }
    },
    /** Whether connected to Clementine, so there's a library to sync. */
    private val connected: () -> Boolean = { App.ClementineConnection?.isConnected == true },
    /** Whether this Clementine's library is on the phone, removing another Clementine's. */
    private val libraryExists: () -> Boolean = {
        LibraryDatabaseHelper().run {
            removeDatabaseIfFromOtherClementine()
            databaseExists()
        }
    },
    /** Browses the library as its search results open: album artist, album, song. */
    newSearchQuery: () -> DynamicSongQuery = { LibrarySearchQuery(App.getApp()) },
    /** The songs of the library matching a search. */
    private val searchLibrary: (String) -> List<SearchCandidate> = { text ->
        LibraryDatabaseHelper().openDatabase(SQLiteDatabase.OPEN_READONLY).use { librarySearchCandidates(it, text) }
    },
    /** How long typing must pause before searching, in milliseconds. */
    private val searchDelay: Long = 150,
    /** Whether Clementine can queue songs to play next ([AddAction.PLAY_NEXT]). */
    val canPlayNext: StateFlow<Boolean> = RemoteRepository.canEnqueueNext,
    /** Empties a playlist, by its id. */
    private val clearPlaylist: (Int) -> Unit = { App.Clementine.playlistManager.clearPlaylist(it) },
    /** Whether songs can be synced from the Clementine connected, so kept on this phone. */
    val syncFrom: StateFlow<RemoteRepository.Syncing> = RemoteRepository.syncing,
    /** Makes rules keeping music on this phone, and syncs them. */
    private val keepRules: (List<SyncRule>) -> Unit = Syncer::keep,
    /** Clementine's smart playlists, which can be played, and kept on this phone when it syncs. */
    val smartPlaylists: StateFlow<List<SmartPlaylist>> = RemoteRepository.smartPlaylists,
    /** How putting smart playlists on the playlist went. */
    smartPlaylistAddResults: Flow<ResponseSmartPlaylistAdd> = RemoteRepository.smartPlaylistAddResults,
    /** Whether Clementine is playing. */
    private val playing: () -> Boolean = { App.Clementine.state == Clementine.State.PLAY },
    /** The albums of the library's songs with these values in these columns: see [SyncSources.albums]. */
    private val albumsOf: (List<String>, List<String>) -> List<Pair<String, String>> = { fields, values ->
        LibraryDatabaseHelper().openDatabase(SQLiteDatabase.OPEN_READONLY).use { SyncSources.albums(it, fields, values) }
    },
    /** What tapping a song does. */
    private val songTap: () -> SongTap = { SongTap.chosen(App.getPreferences()) },
    /** Plays songs from this phone's own playlist; false if this Clementine can't. */
    private val playOnPhonePlaylist: (RequestInsertUrls.Builder.() -> Unit) -> Boolean = PhonePlaylist.shared::play,
) : ViewModel() {

    private val browser = SongBrowser(newQuery)

    private val searchBrowser = SongBrowser(newSearchQuery)

    /** The columns the library's levels group by, read again when the grouping changes. */
    private var fields: List<String> = browser.fields()

    private var searching: Job? = null

    private var openingLevel: Job? = null

    private var openingResult: Job? = null

    private val _state = MutableStateFlow(LibraryState())

    val state: StateFlow<LibraryState> = _state.asStateFlow()

    private val _messages = Channel<Message>(Channel.BUFFERED)

    /** Things to tell the user once, such as songs added to the playlist. */
    val messages: Flow<Message> = _messages.receiveAsFlow()

    /** A message for the user. */
    sealed interface Message {
        /** Some songs were added to the playlist. */
        data class Added(val count: Int) : Message

        /** The library couldn't be synced again, for [reason]; the one on the phone is still there. */
        data class SyncFailed(val reason: DownloaderResult) : Message

        /** [title] will be kept on this phone. */
        data class Kept(val title: String) : Message

        /** How putting a smart playlist on the playlist went, when it's worth saying. */
        data class SmartPlaylistAdded(@StringRes val text: Int) : Message
    }

    private var syncing = false

    /** Whether the library was synced, or that was tried, without being asked. */
    private var updated = false

    private var downloader: ClementineLibraryDownloader? = null

    private val syncListener = object : OnLibraryDownloadListener {
        override fun OnProgressUpdate(progress: Long, total: Int) {
            _state.update { it.copy(status = LibraryStatus.Syncing(progress, total)) }
        }

        override fun OnOptimizeLibrary() {
            _state.update { it.copy(status = LibraryStatus.Optimizing) }
        }

        override fun OnLibraryDownloadFinished(result: DownloaderResult) {
            syncing = false
            downloader = null
            val succeeded = result.result == DownloaderResult.DownloadResult.SUCCESSFUL
            // A failed sync leaves the library that was on the phone, if there was one.
            refresh(failure = result.takeUnless { succeeded })
        }
    }

    /** The grouping and sorting settings change what the levels are. */
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == SharedPreferencesKeys.SP_LIBRARY_GROUPING || key == SharedPreferencesKeys.SP_LIBRARY_SORTING) {
            reload()
        }
    }

    // The smart playlists being put on the playlist, by source id, with what was asked.
    private val adding = HashMap<String, BrowseAddAction>()

    init {
        smartPlaylistAddResults
            .onEach { response ->
                val action = adding.remove(response.smartPlaylistId) ?: return@onEach
                val text = when (response.result) {
                    BrowseAddResult.BROWSE_ADD_RESULT_ADDED -> when (action) {
                        BrowseAddAction.BROWSE_ADD_ACTION_PLAY_NEXT -> R.string.internet_playing_next
                        // Playing it shows in the player.
                        BrowseAddAction.BROWSE_ADD_ACTION_PLAY_NOW, BrowseAddAction.BROWSE_ADD_ACTION_REPLACE -> null
                        else -> R.string.internet_added
                    }
                    BrowseAddResult.BROWSE_ADD_RESULT_GONE -> R.string.internet_gone
                    else -> R.string.internet_not_playable
                }
                if (text != null) {
                    _messages.trySend(Message.SmartPlaylistAdded(text))
                }
            }
            .launchIn(viewModelScope)
        App.getPreferences().registerOnSharedPreferenceChangeListener(settingsListener)
        reload()
    }

    /**
     * The library's screen opened: syncs the library if it isn't on the phone, or hasn't been
     * synced since the app connected, so it's there and up to date without being asked.
     */
    fun onShown() {
        if (!connected()) {
            return
        }
        viewModelScope.launch {
            if (!updated || !withContext(io) { libraryExists() }) {
                updated = true
                sync()
            }
        }
    }

    override fun onCleared() {
        App.getPreferences().unregisterOnSharedPreferenceChangeListener(settingsListener)
        downloader?.removeOnLibraryDownloadListener(syncListener)
    }

    /** Shows the top level again, from the database on this phone if there is one. */
    fun reload() {
        fields = browser.fields()
        viewModelScope.launch {
            val top = withContext(io) {
                try {
                    if (libraryExists()) browser.level(null) else null
                } catch (_: SQLiteException) {
                    null
                }
            }
            _state.update {
                it.copy(
                    status = when {
                        // Still syncing: its progress stays shown.
                        syncing -> it.status
                        top == null -> it.status as? LibraryStatus.Failed ?: LibraryStatus.Missing
                        else -> LibraryStatus.Ready
                    },
                    levels = listOfNotNull(top),
                )
            }
        }
    }

    /**
     * Syncs the library from Clementine, replacing the one on this phone once it's complete; until
     * then, the one on the phone can still be browsed.
     */
    fun sync() {
        if (syncing) {
            return
        }
        syncing = true
        _state.update { it.copy(status = LibraryStatus.Syncing(0, 0)) }
        downloader = startSync(syncListener)
    }

    /**
     * Shows the library on the phone again, after a sync: the levels open stay open, re-read
     * from the new library, or the top level shows if they're gone. If the sync failed, for
     * [failure], that's said in place of the library, or in a message if there's one on the phone.
     */
    private fun refresh(failure: DownloaderResult?) {
        viewModelScope.launch {
            while (true) {
                val opened = _state.value.levels.map { it.opened }
                val levels = withContext(io) {
                    try {
                        if (!libraryExists()) {
                            emptyList()
                        } else {
                            opened.map { browser.level(it) }.takeIf { it.isNotEmpty() && it.last().items.isNotEmpty() }
                                ?: listOf(browser.level(null))
                        }
                    } catch (_: SQLiteException) {
                        // A concurrent library sync can swap or delete library.db mid-query.
                        emptyList()
                    }
                }
                // A level was opened or closed while reading: read what's shown now instead,
                // rather than undo it.
                if (_state.value.levels.map { it.opened } != opened) {
                    continue
                }
                _state.update {
                    it.copy(
                        status = when {
                            // Syncing again already.
                            syncing -> it.status
                            levels.isNotEmpty() -> LibraryStatus.Ready
                            failure != null -> LibraryStatus.Failed(failure)
                            else -> LibraryStatus.Missing
                        },
                        levels = levels,
                    )
                }
                if (failure != null && levels.isNotEmpty()) {
                    _messages.trySend(Message.SyncFailed(failure))
                }
                // What's searched for is searched for again, in the new library.
                search(_state.value.filter, wait = false)
                return@launch
            }
        }
    }

    /**
     * Opens an item: the level below it, or for a song, plays it and those after it, or adds it to
     * the playlist, as [SongTap] says.
     */
    fun open(item: SongSelectItem) {
        val shown = _state.value.shown ?: return
        if (shown.kind == ItemKind.SONG) {
            tap(songTap().songs(shown.items, item), browser)
            return
        }
        // Cancel any prior pending open and check depth/identity to prevent double-tap duplicates
        // or stale IO results landing after back()/refresh().
        openingLevel?.cancel()
        val depth = _state.value.levels.size
        openingLevel = viewModelScope.launch {
            val below = withContext(io) {
                try {
                    browser.level(item)
                } catch (_: SQLiteException) {
                    null
                }
            } ?: return@launch
            _state.update {
                if (it.levels.size == depth && it.shown === shown) it.copy(levels = it.levels + below) else it
            }
        }
    }

    /** Goes up a level; false at the top. */
    fun back(): Boolean {
        openingLevel?.cancel()
        if (_state.value.levels.size <= 1) {
            return false
        }
        _state.update { it.copy(levels = it.levels.dropLast(1)) }
        return true
    }

    /**
     * Searches the whole library for [text], as it's typed, showing what matched in sections; an
     * empty [text] shows the library again.
     */
    fun setFilter(text: String) {
        _state.update { it.copy(filter = text) }
        search(text, wait = true)
    }

    private fun search(text: String, wait: Boolean) {
        searching?.cancel()
        if (text.isBlank()) {
            _state.update { it.copy(search = null) }
            return
        }
        searching = viewModelScope.launch {
            if (wait && searchDelay > 0) {
                delay(searchDelay)
            }
            val sections = withContext(io) {
                // No library, or a search the index can't take, finds nothing.
                val found = runCatching { if (libraryExists()) searchLibrary(text) else emptyList() }
                SearchSections.of(text, found.getOrDefault(emptyList()))
            }
            _state.update { it.copy(search = SearchResults(sections)) }
        }
    }

    /**
     * Opens a search result: the level below an artist or album, or for a song, plays it or adds
     * it to the playlist, as [open] does. An opened album's songs follow each other; others only
     * matched the search, so they play alone.
     */
    fun openResult(item: SongSelectItem) {
        if (item.level == SEARCH_SONG_LEVEL) {
            val page = _state.value.search?.pages?.lastOrNull() as? SearchPage.Opened
            tap(songTap().songs(page?.level?.items.orEmpty(), item), searchBrowser)
            return
        }
        // Cancel earlier opens and check search identity so double-taps or seeAll/back don't race.
        val expected = _state.value.search ?: return
        openingResult?.cancel()
        openingResult = viewModelScope.launch {
            val below = withContext(io) {
                try {
                    searchBrowser.level(item)
                } catch (_: SQLiteException) {
                    null
                }
            } ?: return@launch
            _state.update {
                if (it.search === expected) it.copy(search = it.search.opened(below)) else it
            }
        }
    }

    /** Shows all of a [section] of the search results. */
    fun seeAll(section: SearchSection) {
        openingResult?.cancel()
        _state.update { it.copy(search = it.search?.seeAll(section)) }
    }

    /** Closes the search results' page shown; false at their sections. */
    fun backInResults(): Boolean {
        openingResult?.cancel()
        val search = _state.value.search?.back() ?: return false
        _state.update { it.copy(search = search) }
        return true
    }

    /** Adds the songs of search results [items] to the playlist playing, as [addToPlaylist] does. */
    fun addResults(items: List<SongSelectItem>, action: AddAction = AddAction.APPEND) =
        add(items, action) { searchBrowser.songs(items).mapNotNull { it.url } }

    /** Downloads the songs of search results [items] to this phone. */
    fun downloadResults(items: List<SongSelectItem>) = download { searchBrowser.songs(items).mapNotNull { it.url } }

    /**
     * Adds the songs of [items] (songs, or whatever groups them) to the playlist playing, doing
     * [action]. A new playlist is named after the first of them.
     */
    fun addToPlaylist(items: List<SongSelectItem>, action: AddAction = AddAction.APPEND) =
        add(items, action) { songUrls(items) }

    /** Plays all the songs of [item], such as an album, where a tap on a song plays them. */
    fun playAll(item: SongSelectItem) = play(listOf(item), browser)

    /** Plays all the songs of a search result [item], as [playAll] does. */
    fun playAllResults(item: SongSelectItem) = play(listOf(item), searchBrowser)

    /** Does what tapping a song does with [songs] of [from]: the one tapped, and any that go with it. */
    private fun tap(songs: List<SongSelectItem>, from: SongBrowser) {
        if (songTap() == SongTap.ADD) {
            add(songs, AddAction.PLAY_IF_STOPPED) { from.songs(songs).mapNotNull { it.url } }
        } else {
            play(songs, from)
        }
    }

    private fun play(items: List<SongSelectItem>, from: SongBrowser) =
        add(items, AddAction.PLAY_NOW, onPhonePlaylist = songTap() == SongTap.PLAY_FROM_HERE) {
            from.songs(items).mapNotNull { it.url }
        }

    /** With [onPhonePlaylist], this phone's playlist takes them instead, where Clementine can. */
    private fun add(
        items: List<SongSelectItem>,
        action: AddAction,
        onPhonePlaylist: Boolean = false,
        urls: () -> List<String>,
    ) {
        viewModelScope.launch {
            val urls = withContext(io) {
                try {
                    urls()
                } catch (_: SQLiteException) {
                    emptyList()
                }
            }
            if (urls.isEmpty()) {
                return@launch
            }
            // Playing it shows in the player, so there's nothing to say.
            if (onPhonePlaylist && playOnPhonePlaylist { addAllUrls(urls) }) {
                return@launch
            }
            val playlist = App.Clementine.playlistManager.activePlaylistId
            if (action == AddAction.REPLACE) {
                clearPlaylist(playlist)
            }
            send(action.insert(playlist, App.Clementine.state == Clementine.State.PLAY, items.first().listTitle) {
                addAllUrls(urls)
            })
            _messages.trySend(Message.Added(urls.size))
        }
    }

    /** Downloads the songs of [items] to this phone. */
    fun downloadSongs(items: List<SongSelectItem>) = download { songUrls(items) }

    private fun download(urls: () -> List<String>) {
        viewModelScope.launch {
            val urls = withContext(io) {
                try {
                    urls()
                } catch (_: SQLiteException) {
                    emptyList()
                }
            }
            if (urls.isNotEmpty()) {
                DownloadManager.getInstance().addJob(
                    ClementineMessageFactory.buildDownloadSongsMessage(DownloadItem.Urls, urls))
            }
        }
    }

    private fun songUrls(items: List<SongSelectItem>) = browser.songs(items).mapNotNull { it.url }

    /**
     * Whether [item] can be kept on this phone, when Clementine syncs ([syncFrom]): an artist, an
     * album artist or an album, by name. Albums are kept by album artist, as Clementine files them;
     * artists by artist, and album artists and Various artists as their albums.
     */
    fun canKeep(item: SongSelectItem): Boolean =
        !item.selection.lastOrNull().isNullOrEmpty() && fields.getOrNull(item.level) in KEEPABLE

    /**
     * Keeps [item] on this phone ([canKeep]): its album, or the artist's songs, updated from
     * Clementine as [refreshPolicy] says.
     */
    fun keep(item: SongSelectItem, refreshPolicy: RefreshPolicy = RefreshPolicy.NEVER) {
        if (!syncFrom.value.available || !canKeep(item)) {
            return
        }
        val serverId = syncFrom.value.serverId
        val fields = fields
        viewModelScope.launch {
            val rules = withContext(io) {
                try {
                    if (fields[item.level] == "artist" && item.selection.last() != DynamicSongQuery.VARIOUS_ARTISTS) {
                        listOf(SyncSources.artistRule(serverId, item.selection.last(), refreshPolicy))
                    } else {
                        // One album here can be several in Clementine, filed under different album
                        // artists: keep each.
                        albumsOf(fields.take(item.level + 1), item.selection.toList())
                            .map { (albumArtist, album) -> SyncSources.albumRule(serverId, albumArtist, album, refreshPolicy) }
                    }
                } catch (_: SQLiteException) {
                    emptyList()
                }
            }
            if (rules.isNotEmpty()) {
                keepRules(rules)
                _messages.trySend(Message.Kept(item.listTitle))
            }
        }
    }

    /**
     * Puts [smartPlaylist] on the playlist playing, doing [action], as Clementine does with a
     * smart playlist double-clicked in its library: a dynamic one makes the playlist dynamic.
     * Queueing and new playlists aren't offered for them, so they just add it.
     */
    fun play(smartPlaylist: SmartPlaylist, action: AddAction) {
        val add = when (action) {
            AddAction.PLAY_NOW -> BrowseAddAction.BROWSE_ADD_ACTION_PLAY_NOW
            AddAction.PLAY_IF_STOPPED ->
                if (playing()) BrowseAddAction.BROWSE_ADD_ACTION_APPEND else BrowseAddAction.BROWSE_ADD_ACTION_PLAY_NOW
            AddAction.PLAY_NEXT -> BrowseAddAction.BROWSE_ADD_ACTION_PLAY_NEXT
            AddAction.REPLACE -> BrowseAddAction.BROWSE_ADD_ACTION_REPLACE
            AddAction.APPEND, AddAction.QUEUE, AddAction.NEW_PLAYLIST -> BrowseAddAction.BROWSE_ADD_ACTION_APPEND
        }
        adding[smartPlaylist.id] = add
        send(
            ClementineMessage(
                ClementineMessage.getMessageBuilder(MsgType.REQUEST_SMART_PLAYLIST_ADD).setRequestSmartPlaylistAdd(
                    RequestSmartPlaylistAdd.newBuilder().setSmartPlaylistId(smartPlaylist.id).setAction(add),
                ),
            ),
        )
    }

    /** Keeps the songs [smartPlaylist] makes on this phone, made again as [refreshPolicy] says. */
    fun keep(smartPlaylist: SmartPlaylist, refreshPolicy: RefreshPolicy = RefreshPolicy.ON_CONNECT) {
        if (!syncFrom.value.available) {
            return
        }
        val serverId = syncFrom.value.serverId
        keepRules(listOf(SyncSources.smartPlaylistRule(serverId, smartPlaylist.id, smartPlaylist.name, refreshPolicy)))
        _messages.trySend(Message.Kept(smartPlaylist.name))
    }

    private companion object {
        /** Search results are browsed by album artist, album and title. */
        const val SEARCH_SONG_LEVEL = 2

        /** The levels whose items can be kept on this phone. */
        val KEEPABLE = setOf("artist", "albumartist", "album")
    }
}
