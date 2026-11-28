package org.wikipedia.narration

import kotlin.math.abs
import kotlin.math.roundToInt

/** Connects the words being spoken to the words on the page, and estimates when each is spoken. */
object WordTiming {
    private const val SILENCE_LEVEL = 0.012f
    private const val PAUSE_WEIGHT_COMMA = 3f
    private const val PAUSE_WEIGHT_STOP = 4f
    private const val MIN_WORD_WEIGHT = 2f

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

    /**
     * The sample at which each word ends. The voice reports no timing, so this spreads the audible
     * part of the clip across the words by their length, allowing for pauses at punctuation.
     */
    fun estimateWordEnds(words: List<String>, samples: FloatArray): IntArray {
        if (words.isEmpty()) return IntArray(0)
        var first = 0
        while (first < samples.size - 1 && abs(samples[first]) < SILENCE_LEVEL) first++
        var last = samples.size - 1
        while (last > first && abs(samples[last]) < SILENCE_LEVEL) last--

        val weights = words.map(::spokenWeight)
        val total = weights.sum()
        var elapsed = 0f
        return IntArray(words.size) { index ->
            elapsed += weights[index]
            first + ((last - first) * (elapsed / total)).toInt()
        }
    }

    private fun spokenWeight(word: String): Float {
        val letters = word.count(Char::isLetterOrDigit).toFloat().coerceAtLeast(MIN_WORD_WEIGHT)
        return letters + when (word.lastOrNull()) {
            ',', ';', ':' -> PAUSE_WEIGHT_COMMA
            '.', '!', '?' -> PAUSE_WEIGHT_STOP
            else -> 0f
        }
    }
}
