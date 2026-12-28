package de.qspool.clementineremote.ui.search

import android.database.sqlite.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SearchCandidatesTest {

    private lateinit var db: SQLiteDatabase

    @Before
    fun setUp() {
        db = SQLiteDatabase.create(null)
        db.execSQL("CREATE VIRTUAL TABLE songs_fts USING fts3(artist, albumartist, album, title, filename)")
        for (title in listOf(HINDI, PERSIAN, DECOMPOSED, "Clair de lune", "Rock & Roll")) {
            db.execSQL("INSERT INTO songs_fts VALUES ('Artist', '', 'Album', ?, 'file:///song')", arrayOf(title))
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** The titles of the songs shown for a search of [text]. */
    private fun search(text: String): List<String> =
        SearchSections.of(text, librarySearchCandidates(db, text)).songs.map { it.name }

    @Test
    fun findsWordsWithCombiningMarks() {
        assertEquals(listOf(HINDI), search("\u0939\u093f\u0928\u094d\u0926\u0940"))
        // As it's typed, and in one field.
        assertEquals(listOf(HINDI), search("\u0939\u093f\u0928"))
        assertEquals(listOf(HINDI), search("title:\u0939\u093f\u0928\u094d\u0926\u0940"))
        assertEquals(listOf(DECOMPOSED), search("bjo\u0308rk"))
    }

    @Test
    fun findsWordsWithJoiners() {
        assertEquals(listOf(PERSIAN), search(PERSIAN))
    }

    @Test
    fun splitsWordsAtPunctuation() {
        assertEquals(listOf("Clair de lune"), search("clair-lune"))
        assertEquals(listOf("Rock & Roll"), search("rock & (roll\""))
        // An emoji can end with a mark, but isn't a word.
        assertEquals(listOf("Rock & Roll"), search("\u2764\ufe0f rock"))
        assertEquals(emptyList<String>(), search("\u2764\ufe0f"))
    }

    private companion object {
        /** "Hindi song", in Hindi: its vowels are combining marks. */
        const val HINDI = "\u0939\u093f\u0928\u094d\u0926\u0940 \u0917\u0940\u0924"

        /** "I want", in Persian: one word, with a zero-width non-joiner in it. */
        const val PERSIAN = "\u0645\u06cc\u200c\u062e\u0648\u0627\u0647\u0645"

        /** An o, then its umlaut. */
        const val DECOMPOSED = "Bjo\u0308rk"
    }
}
