package de.qspool.clementineremote.ui.connect

import de.qspool.clementineremote.backend.pairing.RemoteKeys

/**
 * The boxes a pairing code is typed into, one word to a box, and the box being typed in. Only
 * ASCII letters are kept, lower-cased; anything else between letters ends a word, so a space
 * goes to the next box, and pasting the whole code fills every box.
 */
data class WordEntry(val slots: List<String>, val focus: Int) {

    /** [text] is what box [index] holds now, as the keyboard left it. */
    fun typed(index: Int, text: String): WordEntry {
        val words = splitWords(text)
        if (words.size <= 1) {
            val word = words.firstOrNull().orEmpty()
            val ended = word.isNotEmpty() && text.isNotEmpty() && !text.last().isAsciiLetter()
            return WordEntry(slots.replaced(index, word), if (ended) minOf(index + 1, last) else index)
        }
        // Pasted: the whole code fills every box, part of it the boxes from this one on.
        val start = if (words.size >= slots.size) 0 else index
        val filled = slots.toMutableList()
        words.take(slots.size - start).forEachIndexed { i, word -> filled[start + i] = word }
        return WordEntry(filled, minOf(start + words.size, last))
    }

    /** [word] picked from the suggestions for box [index]: it goes in, and typing moves on. */
    fun picked(index: Int, word: String): WordEntry = WordEntry(slots.replaced(index, word), minOf(index + 1, last))

    /** The code to pair with, once every box holds one of [words]; null until then. */
    fun code(words: Set<String>): String? = RemoteKeys.canonicalPairingCode(slots.joinToString(" "), words)

    private val last: Int
        get() = slots.size - 1

    companion object {
        /** No words yet, typing in the first box. */
        val Empty = WordEntry(List(RemoteKeys.PAIRING_CODE_WORDS) { "" }, 0)

        /** How many words are suggested at once. */
        const val MAX_SUGGESTIONS = 4

        /** The [words] that start with what's in a box, in order, unless it's empty. */
        fun suggestions(prefix: String, words: List<String>): List<String> =
            if (prefix.isEmpty()) emptyList() else words.filter { it.startsWith(prefix) }.take(MAX_SUGGESTIONS)

        private fun splitWords(text: String): List<String> {
            val words = mutableListOf<String>()
            val word = StringBuilder()
            for (c in text) {
                if (c.isAsciiLetter()) {
                    word.append(c.lowercaseChar())
                } else if (word.isNotEmpty()) {
                    words += word.toString()
                    word.setLength(0)
                }
            }
            if (word.isNotEmpty()) words += word.toString()
            return words
        }

        private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

        private fun List<String>.replaced(index: Int, value: String): List<String> =
            toMutableList().also { it[index] = value }
    }
}
