package org.wikipedia.narration

/**
 * The pronouncing dictionaries, merged by scripts/build_lexicon.py into one tab-separated file sorted by
 * word: word, then its entry in Misaki's checked list, Misaki's larger list and CMUdict.
 * The file is searched in place, since a map of 250,000 words would take far more memory.
 */
class PronunciationLexicon(private val data: ByteArray) {
    fun checked(word: String): String? = withOtherCase(word) { field(it, 0) }
    fun large(word: String): String? = withOtherCase(word) { field(it, 1) }
    fun cmu(word: String): String? = field(word.lowercase(), 2)

    fun isKnown(word: String) = checked(word) != null || large(word) != null

    /** A word listed only in lower case is also found capitalized, and the other way around. */
    private inline fun withOtherCase(word: String, find: (String) -> String?): String? {
        find(word)?.let { return it }
        if (word.length < 2) return null
        val lower = word.lowercase()
        val capitalized = lower.replaceFirstChar(Char::uppercase)
        return when (word) {
            capitalized -> find(lower)
            lower -> find(capitalized)
            else -> null
        }
    }

    private fun field(word: String, column: Int): String? {
        val key = word.encodeToByteArray()
        var low = 0
        var high = data.size
        while (low < high) {
            var start = (low + high) ushr 1
            while (start > low && data[start - 1] != NEWLINE) start--
            var end = start
            while (end < high && data[end] != NEWLINE) end++
            val order = compareKey(key, start)
            when {
                order == 0 -> return columnAt(start, end, column)
                order < 0 -> high = start
                else -> low = end + 1
            }
        }
        return null
    }

    private fun compareKey(key: ByteArray, lineStart: Int): Int {
        var i = 0
        while (true) {
            val listed = data[lineStart + i]
            if (listed == TAB) return if (i == key.size) 0 else 1
            if (i == key.size) return -1
            val difference = (key[i].toInt() and 0xFF) - (listed.toInt() and 0xFF)
            if (difference != 0) return difference
            i++
        }
    }

    private fun columnAt(lineStart: Int, lineEnd: Int, column: Int): String? {
        var start = lineStart
        repeat(column + 1) {
            while (start < lineEnd && data[start] != TAB) start++
            start++
        }
        if (start >= lineEnd) return null
        var end = start
        while (end < lineEnd && data[end] != TAB) end++
        return if (end > start) data.decodeToString(start, end) else null
    }

    private companion object {
        const val NEWLINE = '\n'.code.toByte()
        const val TAB = '\t'.code.toByte()
    }
}
