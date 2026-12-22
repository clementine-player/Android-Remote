package de.qspool.clementineremote.ui.queue

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.qspool.clementineremote.App
import de.qspool.clementineremote.backend.PhonePlaylist
import de.qspool.clementineremote.backend.RemoteRepository
import de.qspool.clementineremote.backend.downloader.DownloadManager
import de.qspool.clementineremote.backend.listener.OnPlaylistReceivedListener
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineMessageFactory
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.DownloadItem
import de.qspool.clementineremote.backend.player.MyPlaylist
import de.qspool.clementineremote.backend.player.MySong
import de.qspool.clementineremote.backend.sync.RefreshPolicy
import de.qspool.clementineremote.backend.sync.SyncRule
import de.qspool.clementineremote.backend.sync.SyncSources
import de.qspool.clementineremote.backend.sync.Syncer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/** One of Clementine's playlists, to pick. */
data class PlaylistTab(val id: Int, val name: String)

/** The queue screen's state: Clementine's playlists, and the songs of the one shown. */
data class QueueState(
    val playlists: List<PlaylistTab> = emptyList(),
    /** The playlist shown; null when Clementine has none. */
    val shown: PlaylistTab? = null,
    /** The shown playlist's songs, filtered. */
    val songs: List<MySong> = emptyList(),
    /** All of the shown playlist's songs and their length in seconds, filtered or not. */
    val songCount: Int = 0,
    val lengthSeconds: Int = 0,
    /** The index of the song playing, when it's in the shown playlist. */
    val playingIndex: Int? = null,
    /** Whether Clementine is playing it, rather than paused or stopped. */
    val isPlaying: Boolean = false,
    /** While playlists download: how many of how many are in. */
    val loading: Pair<Int, Int>? = null,
    val filter: String = "",
)

/**
 * Clementine's playlists, as the queue screen shows them. It follows Clementine's playlist
 * manager, and sends the screen's commands to Clementine.
 */
class QueueViewModel(
    private val send: (ClementineMessage) -> Unit = RemoteRepository::send,
    /** Whether the Clementine connected syncs songs to the phone. */
    val syncFrom: StateFlow<RemoteRepository.Syncing> = RemoteRepository.syncing,
    /** Makes rules keeping music on this phone, and syncs them. */
    private val keepRules: (List<SyncRule>) -> Unit = Syncer::keep,
    /** Changes when a song tapped plays from this phone's playlist. */
    phonePlays: Flow<Int> = PhonePlaylist.shared.plays,
) : ViewModel() {

    private val playlists = App.Clementine.playlistManager

    /** Bumped whenever the playlist manager says something changed. */
    private val changes = MutableStateFlow(0)

    private val shownId = MutableStateFlow<Int?>(null)

    private val filter = MutableStateFlow("")

    private val loading = MutableStateFlow<Pair<Int, Int>?>(null)

    // Listener fires on the connection thread while load() runs on main; synchronize loading.
    private val loadLock = Any()

    private val listener = object : OnPlaylistReceivedListener {
        // PlaylistManager can pass null if the playlist was closed or missing concurrently.
        override fun onPlaylistReceived(p: MyPlaylist?) = changed()

        override fun onPlaylistSongsReceived(p: MyPlaylist?) {
            loading.update { it?.let { (done, total) -> (done + 1).coerceAtMost(total) to total } }
            changed()
        }

        override fun onAllRequestedPlaylistSongsReceived() {
            synchronized(loadLock) {
                loading.value = null
            }
            changed()
        }

        override fun onAllPlaylistsReceived() {
            changed()
            load()
        }
    }

    init {
        playlists.addOnPlaylistReceivedListener(listener)
        // The queue then shows what's playing, rather than a playlist picked before.
        phonePlays.drop(1).onEach { shownId.value = null }.launchIn(viewModelScope)
    }

    override fun onCleared() {
        playlists.removeOnPlaylistReceivedListener(listener)
    }

    private fun changed() {
        // Atomic update because listener callbacks arrive from the connection thread.
        changes.update { it + 1 }
    }

    // Filter out 1s positionSeconds ticks so snapshot() doesn't copy and filter the full queue
    // every second; === preserves updates when MySong is replaced for metadata/rating changes.
    private val trackPlayback = RemoteRepository.nowPlaying
        .map { it.song to it.isPlaying }
        .distinctUntilChanged { a, b -> a.first === b.first && a.second == b.second }

    val state: StateFlow<QueueState> =
        combine(changes, shownId, filter, loading, trackPlayback) { _, shown, filter, loading, (song, isPlaying) ->
            snapshot(shown, filter, loading, song, isPlaying)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), QueueState())

    private fun snapshot(
        shownId: Int?,
        filter: String,
        loading: Pair<Int, Int>?,
        playing: MySong?,
        isPlaying: Boolean,
    ): QueueState {
        val all = playlists.allPlaylists
        val shown = shownPlaylist(shownId)
        // A copy: Clementine's messages change the playlist on the connection's thread.
        val songs = shown?.playlistSongs?.toList().orEmpty()
        val filtered = if (filter.isBlank()) {
            songs
        } else {
            songs.filter {
                it.title.contains(filter, ignoreCase = true) ||
                    it.artist.contains(filter, ignoreCase = true) ||
                    it.album.contains(filter, ignoreCase = true)
            }
        }
        val playingHere = playing != null && shown != null && shown.id == playlists.activePlaylistId
        return QueueState(
            playlists = all.map { PlaylistTab(it.id, it.name) },
            shown = shown?.let { PlaylistTab(it.id, it.name) },
            songs = filtered,
            songCount = songs.size,
            lengthSeconds = songs.sumOf { it.length.coerceAtLeast(0) },
            playingIndex = if (playingHere) playing.index else null,
            isPlaying = isPlaying,
            loading = loading,
            filter = filter,
        )
    }

    /** Asks Clementine for the songs of the playlists not yet downloaded. */
    fun load() {
        synchronized(loadLock) {
            if (App.ClementineConnection?.isConnected != true || loading.value != null) {
                return
            }
            val requests = playlists.requestAllPlaylistSongs()
            if (requests > 0) {
                loading.value = 0 to requests
            }
        }
        changed()
    }

    fun show(playlist: PlaylistTab) {
        shownId.value = playlist.id
    }

    /** Shows the playlist playing, if there is one. */
    fun showPlaying() {
        playlists.activePlaylist?.let { shownId.value = it.id }
    }

    fun setFilter(text: String) {
        filter.value = text
    }

    /** The playlist picked, else the one playing, else the first. */
    private fun shownPlaylist(id: Int? = shownId.value): MyPlaylist? {
        val all = playlists.allPlaylists
        return all.firstOrNull { it.id == id } ?: playlists.activePlaylist ?: all.firstOrNull()
    }

    private fun shownPlaylistId(): Int? = shownPlaylist()?.id

    /** Plays a song of the shown playlist, which becomes the one playing. */
    fun play(song: MySong) {
        val id = shownPlaylistId() ?: return
        send(ClementineMessageFactory.buildRequestChangeSong(song.index, id))
        playlists.setActivePlaylist(id)
        changed()
    }

    fun download(songs: Collection<MySong>) {
        val urls = songs.mapNotNull { it.url }
        if (urls.isNotEmpty()) {
            DownloadManager.getInstance().addJob(
                ClementineMessageFactory.buildDownloadSongsMessage(DownloadItem.Urls, urls))
        }
    }

    fun remove(songs: Collection<MySong>) {
        val id = shownPlaylistId() ?: return
        send(ClementineMessageFactory.buildRemoveMultipleSongsFromPlaylist(id, songs.toList()))
    }

    fun downloadPlaylist() {
        val id = shownPlaylistId() ?: return
        DownloadManager.getInstance().addJob(
            ClementineMessageFactory.buildDownloadSongsMessage(DownloadItem.APlaylist, id))
    }

    fun clearPlaylist() {
        val id = shownPlaylistId() ?: return
        playlists.clearPlaylist(id)
        changed()
    }

    /**
     * Keeps the playlist shown on this phone, updated from Clementine as [refreshPolicy] says.
     * Returns its name, or null when there's none, or Clementine doesn't sync.
     */
    fun keepPlaylist(refreshPolicy: RefreshPolicy): String? {
        val syncing = syncFrom.value
        val playlist = shownPlaylist() ?: return null
        if (!syncing.available) return null
        keepRules(listOf(SyncSources.playlistRule(syncing.serverId, playlist.id, playlist.name, refreshPolicy)))
        return playlist.name
    }

    fun closePlaylist() {
        val id = shownPlaylistId() ?: return
        send(ClementineMessageFactory.buildClosePlaylist(id))
    }
}
