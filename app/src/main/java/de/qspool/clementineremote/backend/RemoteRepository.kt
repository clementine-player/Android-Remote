package de.qspool.clementineremote.backend

import android.os.Message
import androidx.annotation.VisibleForTesting
import de.qspool.clementineremote.App
import de.qspool.clementineremote.BuildConfig
import de.qspool.clementineremote.backend.ClementinePlayerConnection.ConnectionStatus
import de.qspool.clementineremote.backend.covers.LibraryArtistImages
import de.qspool.clementineremote.backend.covers.LibraryCovers
import de.qspool.clementineremote.backend.listener.PlayerConnectionListener
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.OutputState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseBrowse
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseBrowseAdd
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseSmartPlaylistAdd
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseSyncManifest
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseSyncEdits
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ServerFeature
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SmartPlaylist
import de.qspool.clementineremote.backend.push.Pushes
import de.qspool.clementineremote.backend.streaming.ThisRenderer
import de.qspool.clementineremote.backend.player.MySong
import java.io.File
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Clementine's state as flows that screens observe, instead of each screen receiving
 * Clementine's messages through a Handler. It follows the connection the service opens
 * ([attach]) and re-reads [App.Clementine] after each message that changes it; the messages are
 * parsed into [App.Clementine] before listeners hear of them.
 *
 * Commands still go to the connection's thread as messages ([send]).
 */
object RemoteRepository {

    /** What Clementine is playing, and how. */
    data class NowPlaying(
        val song: MySong?,
        val state: Clementine.State,
        /** In seconds, as Clementine reports it. */
        val positionSeconds: Int,
        /** From 0 to 100. */
        val volume: Int,
        val shuffle: Clementine.ShuffleMode,
        val repeat: Clementine.RepeatMode,
    ) {
        val isPlaying: Boolean get() = state == Clementine.State.PLAY

        // Compare song by reference so a new MySong instance from CURRENT_METAINFO, rating,
        // or tests is never dropped by StateFlow conflation even when metadata matches.
        override fun equals(other: Any?): Boolean = this === other || (
            other is NowPlaying &&
                song === other.song &&
                state == other.state &&
                positionSeconds == other.positionSeconds &&
                volume == other.volume &&
                shuffle == other.shuffle &&
                repeat == other.repeat
            )

        override fun hashCode(): Int {
            var result = System.identityHashCode(song)
            result = 31 * result + state.hashCode()
            result = 31 * result + positionSeconds
            result = 31 * result + volume
            result = 31 * result + shuffle.hashCode()
            result = 31 * result + repeat.hashCode()
            return result
        }
    }

    /** Somewhere Clementine can play: its own computer, or a renderer such as this phone. */
    data class Output(
        /** [LOCAL_OUTPUT] for Clementine's computer. */
        val id: String,
        val name: String,
        val active: Boolean,
        /** Playback is moving to it. */
        val activating: Boolean,
    ) {
        val isThisPhone: Boolean get() = id == ThisRenderer.id()
    }

    /** Where Clementine can play. */
    data class Outputs(
        /** Whether this Clementine can play elsewhere than on its own computer. */
        val supported: Boolean = false,
        val outputs: List<Output> = emptyList(),
    ) {
        val active: Output? get() = outputs.firstOrNull { it.active }

        /** What Clementine calls its computer, if it says. */
        val computerName: String?
            get() = outputs.firstOrNull { it.id == LOCAL_OUTPUT }?.name?.takeIf { it.isNotBlank() }
    }

    /** Whether Clementine's Internet sidebar can be browsed, on which connection. */
    data class Browsing(
        /** Whether this Clementine can be browsed (REQUEST_BROWSE). */
        val supported: Boolean = false,
        /**
         * Counts connections (Clementine's INFO, sent on each). Node ids are valid only on the
         * connection that gave them.
         */
        val connection: Int = 0,
    )

    /** An answer to browsing Clementine's Internet sidebar, and the connection it came on. */
    sealed interface BrowseMessage {
        val connection: Int

        /** A node's children, asked for or changed. */
        data class Browse(override val connection: Int, val response: ResponseBrowse) : BrowseMessage

        /** How putting nodes on the playlist went. */
        data class AddResult(override val connection: Int, val response: ResponseBrowseAdd) : BrowseMessage
    }

    /** Whether songs can be synced from this Clementine to the phone. */
    data class Syncing(
        /**
         * Whether this Clementine syncs (SERVER_FEATURE_SYNC, with a server id), in a build with
         * the features still being built. Without, nothing about syncing shows.
         */
        val supported: Boolean = false,
        /** The Clementine's server_id, which its rules and songs are kept under. */
        val serverId: String = "",
        /** Whether Clementine's settings let the phone download songs. */
        val downloadsAllowed: Boolean = false,
        /**
         * Whether Clementine keeps what the phone reports it keeps (SERVER_FEATURE_SYNC_STATE),
         * to show it in its Devices tab.
         */
        val reportsState: Boolean = false,
        /**
         * Whether Clementine can change the phone's rules (SERVER_FEATURE_SYNC_EDITS): it sends
         * changes made in its Devices tab while the phone is connected.
         */
        val takesEdits: Boolean = false,
    ) {
        val available: Boolean get() = supported && downloadsAllowed
    }

    /** Whether the connection to Clementine is kept from others on the network. */
    enum class Encryption {
        /** Inside TLS, over this device's pairing with that Clementine. */
        ENCRYPTED,

        /** In the clear, with a Clementine that would encrypt once this device pairs with it. */
        PAIRING_OFFERED,

        /** In the clear, with a Clementine that can't encrypt. */
        NOT_OFFERED,
    }

    /** The output id of Clementine's own computer. */
    const val LOCAL_OUTPUT = "local"

    private val _connection = MutableStateFlow(ConnectionStatus.IDLE)

    /** The connection to Clementine. */
    @JvmStatic
    val connection: StateFlow<ConnectionStatus> = _connection.asStateFlow()

    private val _nowPlaying = MutableStateFlow(snapshot())

    @JvmStatic
    val nowPlaying: StateFlow<NowPlaying> = _nowPlaying.asStateFlow()

    private val _lyricsAnswers = MutableStateFlow(0)

    /**
     * How many times Clementine has answered a request for lyrics. The lyrics themselves are
     * added to the song they're for ([MySong.getLyricsProvider]); none may have been found.
     */
    @JvmStatic
    val lyricsAnswers: StateFlow<Int> = _lyricsAnswers.asStateFlow()

    private val _outputs = MutableStateFlow(Outputs())

    /** Where Clementine can play (remote streaming), and where it plays now. */
    @JvmStatic
    val outputs: StateFlow<Outputs> = _outputs.asStateFlow()

    private val _browsing = MutableStateFlow(Browsing())

    /** Whether Clementine's Internet sidebar can be browsed; a new connection each INFO. */
    @JvmStatic
    val browsing: StateFlow<Browsing> = _browsing.asStateFlow()

    private val _syncing = MutableStateFlow(Syncing())

    /** Whether this Clementine can sync songs to the phone; reset on each INFO. */
    @JvmStatic
    val syncing: StateFlow<Syncing> = _syncing.asStateFlow()

    private val _syncManifests = MutableSharedFlow<ResponseSyncManifest>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val _smartPlaylists = MutableStateFlow<List<SmartPlaylist>>(emptyList())

    /**
     * Clementine's smart playlists, which can be played, and kept on this phone when it syncs:
     * asked for on each INFO when Clementine has them (SERVER_FEATURE_SMART_PLAYLISTS), and empty
     * until it answers.
     */
    @JvmStatic
    val smartPlaylists: StateFlow<List<SmartPlaylist>> = _smartPlaylists.asStateFlow()

    private val _smartPlaylistAddResults = MutableSharedFlow<ResponseSmartPlaylistAdd>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** How putting smart playlists on the playlist went: Clementine's SMART_PLAYLIST_ADD_RESULTs. */
    @JvmStatic
    val smartPlaylistAddResults: SharedFlow<ResponseSmartPlaylistAdd> = _smartPlaylistAddResults.asSharedFlow()

    /** Clementine's answers to REQUEST_SYNC_MANIFEST, in the order they came. */
    @JvmStatic
    val syncManifests: SharedFlow<ResponseSyncManifest> = _syncManifests.asSharedFlow()

    private val _syncEdits = MutableSharedFlow<ResponseSyncEdits>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Changes to the phone's rules made in Clementine (SYNC_EDITS), in the order they came. */
    @JvmStatic
    val syncEdits: SharedFlow<ResponseSyncEdits> = _syncEdits.asSharedFlow()

    private val _encryption = MutableStateFlow<Encryption?>(null)

    /** Whether the connection is encrypted, from Clementine's INFO on; null before. */
    @JvmStatic
    val encryption: StateFlow<Encryption?> = _encryption.asStateFlow()

    private val _canEnqueueNext = MutableStateFlow(false)

    /** Whether Clementine can queue songs it's given to play next ([AddAction.PLAY_NEXT]). */
    @JvmStatic
    val canEnqueueNext: StateFlow<Boolean> = _canEnqueueNext.asStateFlow()

    @Volatile
    private var activeConnection: ClementinePlayerConnection? = null

    private val connectionLock = Any()

    private val _browseMessages = MutableSharedFlow<BrowseMessage>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Clementine's answers to browsing its Internet sidebar, in the order they came. */
    @JvmStatic
    val browseMessages: SharedFlow<BrowseMessage> = _browseMessages.asSharedFlow()

    /** The covers of the albums in Clementine's library. */
    val covers = LibraryCovers(folder = { File(App.getApp().cacheDir, "covers") }, send = ::send)

    /** The photos of the artists in Clementine's library. */
    val artistImages = LibraryArtistImages(folder = { File(App.getApp().cacheDir, "artist_images") }, send = ::send)

    /** Whether Clementine plays on this phone (remote streaming). */
    @JvmStatic
    fun isPlayingHere(): Boolean = _outputs.value.active?.isThisPhone == true

    private fun resetConnectionState() {
        _outputs.value = Outputs()
        _syncing.value = Syncing()
        _smartPlaylists.value = emptyList()
        // Keep the monotonic connection counter so in-flight BrowseMessages
        // from a prior connection still fail the epoch check after reset.
        _browsing.value = Browsing(connection = _browsing.value.connection)
        _canEnqueueNext.value = false
        _encryption.value = null
        artistImages.disconnect()
    }

    /** Follows a new connection: its status, and the messages that change what's playing. */
    @JvmStatic
    fun attach(connection: ClementinePlayerConnection) {
        synchronized(connectionLock) {
            // Drop stale per-connection capabilities immediately and ignore late
            // events from any superseded connection instance.
            if (activeConnection !== connection) {
                activeConnection = connection
                _connection.value = ConnectionStatus.IDLE
                resetConnectionState()
            }
        }
        connection.addPlayerConnectionListener(object : PlayerConnectionListener {
            override fun onConnectionStatusChanged(status: ConnectionStatus) {
                synchronized(connectionLock) {
                    if (activeConnection !== connection) {
                        return
                    }
                    _connection.value = status
                    // Reset on RECONNECTING as well as DISCONNECTED: Desktop
                    // drops old RemoteEngine, MediaSync, and browse ids on drop.
                    if (status == ConnectionStatus.DISCONNECTED || status == ConnectionStatus.RECONNECTING) {
                        resetConnectionState()
                    }
                }
            }

            override fun onClementineMessageReceived(message: ClementineMessage) {
                synchronized(connectionLock) {
                    if (activeConnection !== connection) {
                        return
                    }
                    onMessage(message, encrypted = connection.isEncrypted)
                }
            }
        })
    }

    @VisibleForTesting
    internal fun onMessage(message: ClementineMessage, encrypted: Boolean = false) {
        if (message.isErrorMessage) {
            return
        }
        covers.handle(message.message)
        artistImages.handle(message.message)
        when (message.messageType) {
            MsgType.INFO -> {
                val supported = ServerFeature.SERVER_FEATURE_RENDERING in
                    message.message.responseClementineInfo.featuresList
                _outputs.value = _outputs.value.copy(supported = supported)
                if (supported) {
                    send(ClementineMessage.getMessage(MsgType.REQUEST_OUTPUTS))
                }
                _browsing.value = Browsing(
                    supported = ServerFeature.SERVER_FEATURE_BROWSE in
                        message.message.responseClementineInfo.featuresList,
                    connection = _browsing.value.connection + 1,
                )
                _canEnqueueNext.value = ServerFeature.SERVER_FEATURE_ENQUEUE_NEXT in
                    message.message.responseClementineInfo.featuresList
                val info = message.message.responseClementineInfo
                // A paired Clementine's INFO in the clear never comes here: the connection is
                // made again inside TLS first.
                _encryption.value = when {
                    encrypted -> Encryption.ENCRYPTED
                    ServerFeature.SERVER_FEATURE_TLS_PSK in info.featuresList -> Encryption.PAIRING_OFFERED
                    else -> Encryption.NOT_OFFERED
                }
                _syncing.value = Syncing(
                    supported = BuildConfig.TESTING_FEATURES &&
                        ServerFeature.SERVER_FEATURE_SYNC in info.featuresList &&
                        info.serverId.isNotEmpty(),
                    serverId = info.serverId,
                    downloadsAllowed = info.allowDownloads,
                    reportsState = ServerFeature.SERVER_FEATURE_SYNC_STATE in info.featuresList,
                    takesEdits = ServerFeature.SERVER_FEATURE_SYNC_EDITS in info.featuresList,
                )
                // Over this phone's own pairing, which Clementine keeps where to push to with.
                if (encrypted) {
                    Pushes.connected(App.getApp(), info) {
                        // Only while the connection is still to that Clementine.
                        if (_syncing.value.serverId == info.serverId) send(it)
                    }
                }
                PhonePlaylist.shared.connected()
                _smartPlaylists.value = emptyList()
                if (ServerFeature.SERVER_FEATURE_SMART_PLAYLISTS in info.featuresList) {
                    send(ClementineMessage.getMessage(MsgType.REQUEST_SMART_PLAYLISTS))
                }
                refresh()
            }
            MsgType.PLAYLISTS -> PhonePlaylist.shared.playlistsReceived()
            MsgType.BROWSE -> _browseMessages.tryEmit(
                BrowseMessage.Browse(_browsing.value.connection, message.message.responseBrowse))
            MsgType.SYNC_MANIFEST -> _syncManifests.tryEmit(message.message.responseSyncManifest)
            MsgType.SYNC_EDITS -> _syncEdits.tryEmit(message.message.responseSyncEdits)
            MsgType.SMART_PLAYLIST_ADD_RESULT -> _smartPlaylistAddResults.tryEmit(message.message.responseSmartPlaylistAdd)
            MsgType.SMART_PLAYLISTS -> _smartPlaylists.value = message.message.responseSmartPlaylists.smartPlaylistsList
            MsgType.BROWSE_ADD_RESULT -> _browseMessages.tryEmit(
                BrowseMessage.AddResult(_browsing.value.connection, message.message.responseBrowseAdd))
            MsgType.OUTPUTS -> _outputs.value = _outputs.value.copy(
                outputs = message.message.responseOutputs.outputsList.map {
                    Output(
                        id = it.outputId,
                        name = it.displayName,
                        active = it.state == OutputState.OUTPUT_STATE_ACTIVE,
                        activating = it.state == OutputState.OUTPUT_STATE_ACTIVATING,
                    )
                },
            )
            MsgType.CURRENT_METAINFO,
            MsgType.PLAY,
            MsgType.PAUSE,
            MsgType.STOP,
            MsgType.UPDATE_TRACK_POSITION,
            MsgType.SET_VOLUME,
            MsgType.SHUFFLE,
            MsgType.REPEAT,
            MsgType.FIRST_DATA_SENT_COMPLETE -> refresh()
            MsgType.LYRICS -> _lyricsAnswers.value++
            else -> {}
        }
    }

    /** Re-reads [App.Clementine], for changes made here rather than by Clementine's messages. */
    @JvmStatic
    fun refresh() {
        _nowPlaying.value = snapshot()
    }

    private fun snapshot(): NowPlaying = App.Clementine.run {
        NowPlaying(
            song = currentSong,
            state = state,
            positionSeconds = songPosition,
            volume = volume,
            shuffle = shuffleMode,
            repeat = repeatMode,
        )
    }

    /** Sends a command to Clementine, if connected. */
    @JvmStatic
    fun send(message: ClementineMessage) {
        val connection = App.ClementineConnection ?: return
        // The handler exists once the connection thread has started.
        connection.mHandler?.sendMessage(Message.obtain().apply { obj = message })
    }
}
