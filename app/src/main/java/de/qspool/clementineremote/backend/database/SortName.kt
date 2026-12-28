package de.qspool.clementineremote.backend.database

import java.text.CollationKey
import java.text.Collator
import java.util.Collections

/**
 * The order names are listed in, as Clementine sorts its library (LibraryModel::SortTextForArtist),
 * so both list them the same.
 */
object SortName {

    private val PUNCTUATION = Regex("[^\\p{L}\\p{M}\\p{N}_ ]")

    private val ARTICLES = listOf("the", "a", "an")

    private const val UNKNOWN = " unknown"

    private const val VARIOUS = " various"

    /**
     * What [name] is sorted by: it in lower case without punctuation, and with a leading "The", "A"
     * or "An" moved to its end, so "The Beatles" is with the Bs.
     */
    @JvmStatic
    fun key(name: String): String {
        if (name.isEmpty()) {
            return UNKNOWN
        }
        if (name == DynamicSongQuery.VARIOUS_ARTISTS) {
            return VARIOUS
        }
        // Trimmed, as what's left of "? and the Mysterians" starts with a space.
        val key = name.lowercase().replace(PUNCTUATION, "").trim()
        val article = ARTICLES.firstOrNull { key.startsWith("$it ") } ?: return key
        return key.drop(article.length + 1).trim() + ", " + article
    }

    /**
     * [items] in order of their [name]s for the phone's language, whatever their case or accents.
     * Those with no letters or numbers are first, then those with no name, then Various artists,
     * which stays at the top when [descending]. Names differing only in case are in a fixed order, "Apple" before "apple", and
     * items with the same name stay in the order they're in.
     */
    @JvmStatic
    fun sorted(
        items: List<SongSelectItem>,
        descending: Boolean,
        name: (SongSelectItem) -> String,
    ): List<SongSelectItem> {
        val collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
        // Many songs have the same album.
        val entries = HashMap<String, Entry>()
        val inOrder = compareBy<Entry> { it.rank }.thenBy { it.key }.thenBy { it.name }
        val order = if (descending) {
            compareByDescending<Entry> { it.name == DynamicSongQuery.VARIOUS_ARTISTS }.then(Collections.reverseOrder(inOrder))
        } else {
            inOrder
        }
        return items
            .map { item -> entries.getOrPut(name(item)) { Entry(name(item), collator) } to item }
            .sortedWith(compareBy(order) { it.first })
            .map { it.second }
    }

    private class Entry(val name: String, collator: Collator) {
        private val sortKey = key(name)

        /** The order of what comes before other names: not every collator puts spaces first. */
        val rank = when (sortKey) {
            "" -> 0
            UNKNOWN -> 1
            VARIOUS -> 2
            else -> 3
        }

        val key: CollationKey = collator.getCollationKey(sortKey)
    }
}
