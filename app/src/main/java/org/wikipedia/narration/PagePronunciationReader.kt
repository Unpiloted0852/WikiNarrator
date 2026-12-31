package org.wikipedia.narration

import org.jsoup.nodes.Element

/** Collects the English pronunciations an article prints next to its words, such as "Lovelace (/ˈlʌvlɪs/)". */
object PagePronunciationReader {
    private const val SELECTOR = "span.IPA[lang^=en]"
    private const val BLOCKS = "p, li, dd, blockquote"
    private const val WORDS_SEARCHED = 6
    private const val MIN_WORD_LENGTH = 4
    private const val MIN_AGREEMENT = 0.6f
    private val SLASHED = Regex("""/([^/]+)/""")
    private val WORD = Regex("""[\p{L}'’-]+""")
    private val SOUND_OF_LETTER = mapOf('c' to 'k', 'q' to 'k', 'x' to 'k', 'z' to 's', 'ʃ' to 's', 'ʒ' to 's', 'ʧ' to 't', 'ʤ' to 'j', 'g' to 'j',
        'ɡ' to 'j', 'ɹ' to 'r', 'ŋ' to 'n', 'T' to 't', 'θ' to 't', 'ð' to 't', 'v' to 'f')

    fun read(root: Element): Map<String, String> {
        val found = mutableMapOf<String, String>()
        root.select(SELECTOR).forEach { span ->
            val spoken = SLASHED.find(span.text())?.groupValues?.get(1)?.split(Regex("""\s+"""))?.map { Ipa.toVoice(it) } ?: return@forEach
            if (spoken.any { it == null }) return@forEach
            val block = span.parents().firstOrNull { it.`is`(BLOCKS) } ?: return@forEach
            val before = WORD.findAll(block.text().substringBefore(span.text())).map { it.value }.toList()
            // The guide belongs to the nearest words before it that it could be a reading of.
            for (skipped in 0..WORDS_SEARCHED) {
                val words = before.dropLast(skipped).takeLast(spoken.size)
                if (words.size < spoken.size) break
                if (words.zip(spoken).all { (word, sounds) -> agrees(word, sounds!!) }) {
                    words.zip(spoken).filter { it.first.length >= MIN_WORD_LENGTH }.forEach { (word, sounds) ->
                        found.putIfAbsent(word.lowercase().replace('’', '\''), sounds!!)
                    }
                    break
                }
            }
        }
        return found
    }

    /** Whether the consonants of [word] and [sounds] mostly match, in order. */
    internal fun agrees(word: String, sounds: String): Boolean {
        val written = consonants(word.lowercase().replace("ph", "f").replace("ck", "k"))
        val heard = consonants(sounds)
        if (heard.isEmpty() || written.isEmpty()) return heard.isEmpty() && written.isEmpty()
        var previous = IntArray(heard.length + 1)
        written.forEach { letter ->
            val row = IntArray(heard.length + 1)
            heard.forEachIndexed { i, sound -> row[i + 1] = if (letter == sound) previous[i] + 1 else maxOf(previous[i + 1], row[i]) }
            previous = row
        }
        return previous.last() >= MIN_AGREEMENT * maxOf(written.length, heard.length)
    }

    private fun consonants(text: String): String {
        val mapped = text.map { SOUND_OF_LETTER[it] ?: it }.filter { it in "bdfjklmnprst" }
        return mapped.filterIndexed { i, c -> i == 0 || mapped[i - 1] != c }.joinToString("")
    }
}
