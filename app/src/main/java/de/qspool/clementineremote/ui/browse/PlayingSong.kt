package de.qspool.clementineremote.ui.browse

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.qspool.clementineremote.backend.RemoteRepository
import de.qspool.clementineremote.backend.database.SongSelectItem
import de.qspool.clementineremote.backend.player.MySong
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The song Clementine is playing, or has paused, to mark in lists of songs. */
internal class PlayingSong(private val song: MySong, val isPlaying: Boolean) {
    private val url = Uri.decode(song.url.orEmpty())

    /**
     * Whether [item], a song, is this one. Clementine writes a song's URL with fewer characters
     * escaped than the library does. A cue sheet's tracks share their file's URL, so a file's
     * title has to match too; a stream's title is that of whatever it's playing.
     */
    fun matches(item: SongSelectItem): Boolean {
        if (url.isEmpty() || Uri.decode(item.url) != url) {
            return false
        }
        val title = item.selection?.lastOrNull().orEmpty()
        return !song.isLocal || title.isEmpty() || title == song.title
    }
}

/** The song [BrowseRow] marks as playing. */
internal val LocalPlayingSong = compositionLocalOf<PlayingSong?> { null }

/** Marks the song Clementine is playing in the lists of [content]. */
@Composable
internal fun MarkPlayingSong(content: @Composable () -> Unit) {
    // Not the position, which changes every second.
    val playing by remember {
        RemoteRepository.nowPlaying.map { it.song to it.isPlaying }.distinctUntilChanged()
            .map { (song, isPlaying) -> song?.let { PlayingSong(it, isPlaying) } }
    }.collectAsStateWithLifecycle(null)
    CompositionLocalProvider(LocalPlayingSong provides playing, content = content)
}
