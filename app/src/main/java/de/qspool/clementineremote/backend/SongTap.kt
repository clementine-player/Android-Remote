package de.qspool.clementineremote.backend

import android.content.SharedPreferences
import de.qspool.clementineremote.SharedPreferencesKeys

/**
 * What tapping a song in the library or search results does, chosen under When I tap a song in
 * Settings. The values are the iOS app's.
 */
enum class SongTap(val value: String) {
    /** Plays it and the songs after it, in this phone's own playlist ([PhonePlaylist]), in place of what was there. */
    PLAY_FROM_HERE("phone"),

    /** Plays it and the songs after it, added to the current playlist. */
    PLAY_FROM_HERE_IN_PLAYLIST("current"),

    /**
     * Adds it to the current playlist, and plays it if Clementine isn't playing, as
     * double-clicking a song in Clementine does by default.
     */
    ADD("add");

    /** [item], and the [items] after it when they go with it. */
    fun <T> songs(items: List<T>, item: T): List<T> {
        val index = items.indexOfFirst { it === item }
        return if (this == ADD || index == -1) listOf(item) else items.drop(index)
    }

    companion object {
        fun chosen(preferences: SharedPreferences): SongTap {
            val value = preferences.getString(SharedPreferencesKeys.SP_SONG_TAP, null)
            return entries.firstOrNull { it.value == value } ?: PLAY_FROM_HERE
        }
    }
}
