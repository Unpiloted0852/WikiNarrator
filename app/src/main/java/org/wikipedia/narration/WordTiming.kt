package org.wikipedia.narration

import kotlin.math.roundToInt

/** Connects the words being spoken to the words on the page. */
object WordTiming {
    /**
     * For each spoken word, the index of the page word it came from. Words that survived
     * unchanged anchor the alignment, and rewritten ones ("1939" as "nineteen thirty-nine") are
     * spread evenly between the anchors around them.
     */
    fun alignToSource(spokenWords: List<String>, sourceWords: List<String>): IntArray {
        if (spokenWords.isEmpty()) return IntArray(0)
        if (sourceWords.isEmpty()) return IntArray(spokenWords.size)
        val spoken = spokenWords.map(::comparable)
        val source = sourceWords.map(::comparable)
        val best = Array(spoken.size + 1) { IntArray(source.size + 1) }
        for (i in spoken.indices.reversed()) {
            for (j in source.indices.reversed()) {
                best[i][j] = if (spoken[i].isNotEmpty() && spoken[i] == source[j]) best[i + 1][j + 1] + 1
                else maxOf(best[i + 1][j], best[i][j + 1])
            }
        }
        val anchors = IntArray(spoken.size) { -1 }
        var i = 0
        var j = 0
        while (i < spoken.size && j < source.size) {
            when {
                spoken[i].isNotEmpty() && spoken[i] == source[j] -> anchors[i++] = j++
                best[i + 1][j] >= best[i][j + 1] -> i++
                else -> j++
            }
        }
        return fillBetweenAnchors(anchors, source.lastIndex)
    }

    private fun fillBetweenAnchors(anchors: IntArray, lastSource: Int): IntArray {
        val result = anchors.copyOf()
        var previousIndex = -1
        var previousValue = 0
        var i = 0
        while (i <= result.size) {
            if (i == result.size || result[i] >= 0) {
                val nextValue = if (i == result.size) lastSource else result[i]
                val gap = i - previousIndex
                for (k in previousIndex + 1 until i) {
                    result[k] = previousValue + ((nextValue - previousValue) * (k - previousIndex).toFloat() / gap).roundToInt()
                }
                if (i < result.size) {
                    previousIndex = i
                    previousValue = result[i]
                }
            }
            i++
        }
        return result
    }

    private fun comparable(word: String) = word.lowercase().filter(Char::isLetterOrDigit)
}
