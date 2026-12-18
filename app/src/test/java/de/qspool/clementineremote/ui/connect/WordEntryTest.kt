package de.qspool.clementineremote.ui.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Typing, pasting and picking the eight words of a pairing code. */
class WordEntryTest {

    private val code = listOf("mango", "dime", "prong", "bok", "canal", "fig", "otter", "zest")
    private val words = (code + listOf("candy", "cane", "canon", "cantor", "canvas")).sorted()

    @Test
    fun spaceGoesToTheNextBox() {
        val entry = WordEntry.Empty.typed(0, "mang").typed(0, "mango ")
        assertEquals("mango", entry.slots[0])
        assertEquals(1, entry.focus)
    }

    @Test
    fun aSpaceInAnEmptyBoxStaysThere() {
        val entry = WordEntry.Empty.typed(2, " ")
        assertEquals("", entry.slots[2])
        assertEquals(2, entry.focus)
    }

    @Test
    fun keepsOnlyLettersLowerCased() {
        val entry = WordEntry.Empty.typed(0, "MANGO")
        assertEquals("mango", entry.slots[0])
        assertEquals(0, entry.focus)
        // Letters other than ASCII ones aren't in any word, so they end one.
        assertEquals(listOf("ma", "go"), WordEntry.Empty.typed(0, "mañgo").slots.take(2))
    }

    @Test
    fun pastingTheWholeCodeFillsEveryBox() {
        val entry = WordEntry.Empty.typed(3, "Mango-dime-prong-bok\ncanal fig, otter zest")
        assertEquals(code, entry.slots)
        assertEquals(7, entry.focus)
        assertEquals(code.joinToString("-"), entry.code(words.toSet()))
    }

    @Test
    fun pastingPartOfTheCodeFillsTheBoxesFromThatOne() {
        val entry = WordEntry.Empty.typed(0, "mango dime ").typed(2, "prong bok canal")
        assertEquals(listOf("mango", "dime", "prong", "bok", "canal", "", "", ""), entry.slots)
        assertEquals(5, entry.focus)
    }

    @Test
    fun pastingMoreThanFitsStopsAtTheLastBox() {
        val entry = WordEntry.Empty.typed(6, "otter zest mango")
        assertEquals(listOf("otter", "zest"), entry.slots.takeLast(2))
        assertEquals(7, entry.focus)
    }

    @Test
    fun noCodeUntilEveryBoxHoldsAWord() {
        var entry = WordEntry.Empty
        code.dropLast(1).forEachIndexed { i, word -> entry = entry.typed(i, "$word ") }
        assertNull(entry.code(words.toSet()))
        assertNull(entry.typed(7, "zesty").code(words.toSet()))
        assertEquals(code.joinToString("-"), entry.typed(7, "zest").code(words.toSet()))
    }

    @Test
    fun suggestsWordsStartingWithWhatsTyped() {
        assertEquals(listOf("canal", "candy", "cane", "canon"), WordEntry.suggestions("can", words))
        assertEquals(listOf("zest"), WordEntry.suggestions("z", words))
        assertEquals(emptyList<String>(), WordEntry.suggestions("", words))
    }

    @Test
    fun pickingASuggestionMovesOn() {
        val entry = WordEntry.Empty.typed(4, "can").picked(4, "canal")
        assertEquals("canal", entry.slots[4])
        assertEquals(5, entry.focus)
        assertEquals(7, WordEntry.Empty.picked(7, "zest").focus)
    }
}
