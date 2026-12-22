package de.qspool.clementineremote.backend

import android.content.SharedPreferences
import android.os.SystemClock
import androidx.core.content.edit
import de.qspool.clementineremote.App
import de.qspool.clementineremote.R
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestInsertUrls
import de.qspool.clementineremote.backend.player.MyPlaylist
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The playlist in Clementine that songs tapped on this phone play from, remembered per Clementine.
 * Each tap replaces what's in it, so nothing else may be mistaken for it: Clementine can give a
 * closed playlist's id to the next one created, and another Clementine can answer at the same
 * address. So it's only this phone's while it has the name it was last known by. Renaming it is
 * followed while connected; renamed while the phone was away, it's left alone, and another is made.
 *
 * Clementine's messages come on the connection's thread and taps on the main one.
 */
class PhonePlaylist(
    private val send: (ClementineMessage) -> Unit = RemoteRepository::send,
    private val playlists: () -> List<MyPlaylist> = { App.Clementine.playlistManager.allPlaylists },
    private val clearPlaylist: (Int) -> Unit = { App.Clementine.playlistManager.clearPlaylist(it) },
    /** Whether this Clementine can empty playlists, as from 1.4. */
    private val supported: () -> Boolean = { App.Clementine.supportsClearPlaylist() },
    /**
     * What the connected Clementine is remembered by: its own id, which outlives a change of
     * address, or for one that doesn't say, its address.
     */
    private val server: () -> String = {
        RemoteRepository.syncing.value.serverId.ifEmpty {
            App.getPreferences().getString(SharedPreferencesKeys.SP_KEY_IP, "").orEmpty()
        }
    },
    private val preferences: () -> SharedPreferences = { App.getPreferences() },
    private val newName: () -> String = { App.getApp().getString(R.string.phone_playlist_name) },
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private class Creating(val name: String, val before: Set<Int>, val since: Long) {
        /** What was tapped while it was being created: only the last tap plays. */
        var next: (RequestInsertUrls.Builder.() -> Unit)? = null
    }

    /** The playlist's id, once it's been seen on this connection. */
    private var seen: Int? = null

    private var creating: Creating? = null

    private val _plays = MutableStateFlow(0)

    /** How many times something has played from here, so the queue can show it. */
    val plays: StateFlow<Int> = _plays.asStateFlow()

    /**
     * Plays [songs] in place of what's in the playlist, creating it the first time. False if this
     * Clementine can't.
     */
    @Synchronized
    fun play(songs: RequestInsertUrls.Builder.() -> Unit): Boolean {
        if (!supported()) {
            return false
        }
        _plays.value++
        val playlist = current()
        val pending = creating?.takeIf { clock() - it.since < CREATE_TIMEOUT_MS }
        when {
            playlist != null -> replace(playlist, songs)
            pending != null -> pending.next = songs
            else -> {
                val name = newName()
                creating = Creating(name, playlists().map { it.id }.toSet(), clock())
                send(AddAction.PLAY_NOW.insert(0, isPlaying = false, newPlaylistName = "") {
                    setNewPlaylistName(name)
                    songs()
                })
            }
        }
        return true
    }

    /** A connection to Clementine was made: what happened to the playlist meanwhile isn't known. */
    @Synchronized
    fun connected() {
        seen = null
        creating = null
    }

    /** Clementine said what playlists it has. */
    @Synchronized
    fun playlistsReceived() {
        val waiting = creating
        val created = waiting?.let { playlists().firstOrNull { p -> p.id !in waiting.before && p.name == waiting.name } }
        if (created == null) {
            current()
            return
        }
        creating = null
        remember(created)
        waiting.next?.let { replace(created, it) }
    }

    /** This phone's playlist in the Clementine connected; null if there's none, or it's been closed. */
    @Synchronized
    fun current(): MyPlaylist? {
        // Saved as "id name".
        val saved = preferences().getString(key(), null) ?: return null
        val id = saved.substringBefore(' ').toIntOrNull()
        val playlist = playlists().firstOrNull { it.id == id && !it.isClosed }
        if (playlist == null || (playlist.name != saved.substringAfter(' ') && seen != id)) {
            seen = null
            preferences().edit { remove(key()) }
            return null
        }
        remember(playlist)
        return playlist
    }

    private fun remember(playlist: MyPlaylist) {
        seen = playlist.id
        preferences().edit { putString(key(), "${playlist.id} ${playlist.name}") }
    }

    private fun replace(playlist: MyPlaylist, songs: RequestInsertUrls.Builder.() -> Unit) {
        clearPlaylist(playlist.id)
        send(AddAction.REPLACE.insert(playlist.id, isPlaying = false, newPlaylistName = "", songs = songs))
    }

    private fun key() = SharedPreferencesKeys.SP_PHONE_PLAYLIST + server()

    companion object {
        /** How long to wait for Clementine to create the playlist before asking again. */
        private const val CREATE_TIMEOUT_MS = 5_000L

        /** For the Clementine connected. */
        val shared: PhonePlaylist by lazy { PhonePlaylist() }
    }
}
