package de.qspool.clementineremote.backend.database

import org.junit.Assert.assertEquals
import org.junit.Test

class SortNameTest {

    @Test
    fun sortsNamesByWhatClementineDoes() {
        val keys = mapOf(
            "The Beatles" to "beatles, the",
            "A Tribe Called Quest" to "tribe called quest, a",
            "An Album" to "album, an",
            "(The) Verve" to "verve, the",
            "The The" to "the, the",
            // Only whole words are articles.
            "Thelonious Monk" to "thelonious monk",
            "A" to "a",
            "a-ha" to "aha",
            "Anthrax" to "anthrax",
            "...And Justice for All" to "and justice for all",
            "AC/DC" to "acdc",
            "!!!" to "",
            // Without the spaces punctuation leaves.
            "? and the Mysterians" to "and the mysterians",
            "! The Band" to "band, the",
            "The - Beatles" to "beatles, the",
            "The !" to "the",
            "( Unknown )" to "unknown",
            "Érik Satie" to "érik satie",
            "Кино" to "кино",
            "" to " unknown",
            DynamicSongQuery.VARIOUS_ARTISTS to " various",
        )
        assertEquals(keys, keys.mapValues { SortName.key(it.key) })
    }
}
