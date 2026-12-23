package de.qspool.clementineremote.ui.browse

import de.qspool.clementineremote.backend.database.DynamicSongQuery
import de.qspool.clementineremote.backend.database.SongSelectItem

/** What the items of a level group: their field decides their icon. */
enum class ItemKind { SOURCE, ARTIST, ALBUM, GENRE, YEAR, SONG }

/** One level of songs browsed: the items under what was opened (nothing at the top). */
data class BrowseLevel(
    /** What was opened to get here; null at the top. */
    val opened: SongSelectItem?,
    val kind: ItemKind,
    val items: List<SongSelectItem>,
    /**
     * What the items are listed under, when they're an artist's songs: their albums (or years), in
     * order. Together they hold every item.
     */
    val sections: List<BrowseSection> = emptyList(),
    /** What kind of item [opened] is, such as [ItemKind.ARTIST]; null at the top. */
    val openedKind: ItemKind? = null,
)

/** Some of a level's items under what groups them, such as an artist's songs on one album. */
data class BrowseSection(
    /** The group, which can be added, downloaded or kept as when it's an item of its own. */
    val item: SongSelectItem,
    val kind: ItemKind,
    /** Where its items are in the level's. */
    val range: IntRange,
)

/**
 * Songs in a database, browsed level by level as a [DynamicSongQuery] groups them: the library,
 * or a global search's results. Its methods query the database, so call them off the main thread.
 */
class SongBrowser(private val newQuery: () -> DynamicSongQuery) {

    /**
     * The items under [opened] (the top level for null). An artist opens to all their songs, in
     * sections by the level between, such as their albums.
     */
    fun level(opened: SongSelectItem?): BrowseLevel {
        val depth = opened?.let { it.level + 1 } ?: 0
        return query { query ->
            if (opened != null && opensToSongs(query, opened)) {
                return@query songsLevel(query, opened)
            }
            query.level = depth
            query.selection = opened?.selection ?: emptyArray()
            BrowseLevel(
                opened,
                kind(query, depth),
                query.selectData(),
                openedKind = opened?.let { kind(query, it.level) },
            )
        }
    }

    /**
     * Whether [item] is an artist with a level between them and their songs. Not Various artists,
     * which holds every compilation: its albums have little to do with each other, and there can be
     * very many.
     */
    private fun opensToSongs(query: DynamicSongQuery, item: SongSelectItem): Boolean =
        item.level + 1 < query.maxLevels - 1 &&
            kind(query, item.level) == ItemKind.ARTIST &&
            item.selection.last() != DynamicSongQuery.VARIOUS_ARTISTS

    /** All the songs of [artist], in sections by the level below it. */
    private fun songsLevel(query: DynamicSongQuery, artist: SongSelectItem): BrowseLevel {
        val level = artist.level + 1
        val kind = kind(query, level)
        query.selection = artist.selection
        query.level = level
        val groups = query.selectData()
        query.level = query.maxLevels - 1
        val songs = query.selectData().groupByTo(mutableMapOf()) { it.selection[level] }

        val items = mutableListOf<SongSelectItem>()
        val sections = mutableListOf<BrowseSection>()
        for (group in groups) {
            // Taken out, as a missing name and an empty one are two groups with the same name.
            val own = songs.remove(group.selection[level]) ?: continue
            if (kind == ItemKind.YEAR && group.selection[level].isNotEmpty()) {
                // All the year's songs are listed, not only those on the album it's titled with.
                group.listTitle = group.selection[level]
            }
            own.forEach { it.listSubtitle = subtitle(it, artist, kind) }
            sections += BrowseSection(group, kind, items.size until items.size + own.size)
            items += own
        }
        return BrowseLevel(artist, ItemKind.SONG, items, sections, openedKind = ItemKind.ARTIST)
    }

    /** What the headers over [song] don't say already: another artist, or its album, under a year. */
    private fun subtitle(song: SongSelectItem, artist: SongSelectItem, section: ItemKind): String = listOfNotNull(
        song.artist.takeIf { it != artist.selection.last() },
        song.album.takeIf { section != ItemKind.ALBUM },
    ).filter { it.isNotEmpty() }.joinToString(" / ")

    /** The songs [items] are or group. */
    fun songs(items: List<SongSelectItem>): List<SongSelectItem> = query { query ->
        val songLevel = query.maxLevels - 1
        items.flatMap { item ->
            if (item.level == songLevel) {
                listOf(item)
            } else {
                query.level = songLevel
                query.selection = item.selection
                query.selectData()
            }
        }
    }

    /** The columns the levels group by, from the top down; "title" for songs. */
    fun fields(): List<String> = newQuery().let { query -> (0 until query.maxLevels).map(query::getField) }

    private fun <T> query(block: (DynamicSongQuery) -> T): T {
        val query = newQuery()
        query.openDatabase()
        try {
            return block(query)
        } finally {
            query.closeDatabase()
        }
    }

    private fun kind(query: DynamicSongQuery, level: Int): ItemKind = when {
        level == query.maxLevels - 1 -> ItemKind.SONG
        else -> when (query.getField(level)) {
            "search_provider" -> ItemKind.SOURCE
            "album" -> ItemKind.ALBUM
            "genre" -> ItemKind.GENRE
            "year" -> ItemKind.YEAR
            else -> ItemKind.ARTIST
        }
    }
}
