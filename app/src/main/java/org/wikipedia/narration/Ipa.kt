package org.wikipedia.narration

/** Turns IPA as Wikipedia writes it into the alphabet the voice was trained on. */
object Ipa {
    private const val VOWELS = "AIOWYiuæɑɔəɛɜɪʊʌᵻᵊ"
    private const val FLAPPABLE = "AIOWYiuæɑəɛɪɹʊʌ"
    private const val STRESSES = "ˈˌ"
    private const val ALLOWED = "AIOWYbdfhijklmnpstuvwzæðŋɑɔəɛɜɡɪɹʃʊʌʒʤʧˈˌθᵊᵻT"

    // Longest first, since each is matched at the current position in turn.
    private val SOUNDS = listOf(
        "aɪər" to "Iəɹ", "aʊər" to "Wəɹ", "ɔɪər" to "Yəɹ",
        "t͡ʃ" to "ʧ", "d͡ʒ" to "ʤ", "ɜːr" to "ɜɹ", "ɔːr" to "ɔɹ", "ɑːr" to "ɑɹ", "ɛər" to "ɛɹ", "ɪər" to "ɪɹ", "ʊər" to "ʊɹ",
        "oʊ" to "O", "əʊ" to "O", "eɪ" to "A", "aɪ" to "I", "aʊ" to "W", "ɔɪ" to "Y", "tʃ" to "ʧ", "dʒ" to "ʤ",
        "l̩" to "ᵊl", "n̩" to "ᵊn", "m̩" to "ᵊm", "ɜː" to "ɜɹ", "ɒ" to "ɑ", "ɚ" to "əɹ", "ɝ" to "ɜɹ", "ɐ" to "ə", "ɨ" to "ᵻ",
        "e" to "ɛ", "a" to "ɑ", "o" to "O", "r" to "ɹ", "g" to "ɡ", "ɾ" to "T", "ɫ" to "l", "ʍ" to "w", "x" to "k"
    )

    /** Null when it holds a sound English doesn't have, or no vowel at all. */
    fun toVoice(ipa: String): String? {
        val source = ipa.replace("ɪ̯", "ɪ").replace("ʊ̯", "ʊ").filter { it !in " .()·‧‿" }
        val out = StringBuilder()
        var i = 0
        while (i < source.length) {
            val match = SOUNDS.firstOrNull { source.startsWith(it.first, i) }
            when {
                match != null -> { out.append(match.second); i += match.first.length }
                source[i] == 'ː' -> i++
                source[i] in ALLOWED -> out.append(source[i++])
                else -> return null
            }
        }
        return stressVowels(out).takeIf { result -> result.any { it in VOWELS } }?.let(::flap)
    }

    /** IPA marks a stressed syllable at its start, while the voice expects the mark right before the vowel. */
    fun stressVowels(sounds: CharSequence): String {
        val out = StringBuilder()
        var stress: Char? = null
        sounds.forEach { sound ->
            if (sound in STRESSES) {
                stress = sound
            } else {
                if (sound in VOWELS) {
                    stress?.let(out::append)
                    stress = null
                }
                out.append(sound)
            }
        }
        return out.toString()
    }

    /** The American soft t of "water". */
    fun flap(sounds: String): String {
        return buildString {
            sounds.forEachIndexed { i, sound ->
                val isFlapped = sound == 't' && i > 0 && sounds[i - 1] in FLAPPABLE && sounds.getOrNull(i + 1)?.let { it in VOWELS } == true
                append(if (isFlapped) 'T' else sound)
            }
        }
    }
}
