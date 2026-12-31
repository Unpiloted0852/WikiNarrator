package org.wikipedia.narration

import org.jsoup.nodes.Element

/**
 * Finds the scientific names on a page, and works out how the ones in no dictionary are said, in the
 * voice's own sounds. Pronunciation follows the traditional English reading of scientific names:
 * "Canis" is "KAY-niss" and "Rosaceae" is "roh-ZAY-see-ee".
 */
object LatinNames {
    private const val PRIMARY = "ˈ"
    private const val SECONDARY = "ˌ"
    private const val VOWELS = "aeiouy"

    private val KNOWN_WORDS = mapOf(
        "homo" to "hˈOmO", "sapiens" to "sˈApiənz", "rex" to "ɹˈɛks", "coli" to "kˈOlI",
        "canis" to "kˈAnɪs", "felis" to "fˈilɪs", "lupus" to "lˈupəs", "catus" to "kˈATəs",
        "escherichia" to "ˌɛʃəɹˈɪkiə", "quercus" to "kwˈɜɹkəs", "robur" to "ɹˈObəɹ", "alba" to "ˈælbə",
        "tyrannosaurus" to "tɪɹˌænəsˈɔɹəs", "familiaris" to "fəmˌɪliˈɛɹɪs", "drosophila" to "dɹəsˈɑfələ",
        "melanogaster" to "mˌɛlənOɡˈæstəɹ", "elegans" to "ˈɛləɡənz", "ursus" to "ˈɜɹsəs", "arctos" to "ˈɑɹktɑs",
        "panthera" to "pˈænθəɹə", "leo" to "lˈiO", "tigris" to "tˈIɡɹɪs", "pinus" to "pˈInəs",
        "haliaeetus" to "hˌæliˈiTəs", "leucocephalus" to "lˌukəsˈɛfələs", "caenorhabditis" to "sˌinəɹæbdˈITɪs",
        "menziesii" to "mɛnzˈiziˌI", "rosaceae" to "ɹOzˈAsiˌi"
    )

    /** An ending's sounds. Without a main stress of its own, it puts the stress on the syllable before it. */
    private val RANK_ENDINGS = listOf(
        "iformes" to "əfˈɔɹmiz", "oideae" to "ˈYdiˌi", "oidea" to "ˈYdiə", "aceae" to "ˈAsiˌi", "idae" to "ɪdˌi", "inae" to "ˈInˌi"
    )
    private val ENDINGS = RANK_ENDINGS + listOf(
        "saurus" to "sˈɔɹəs", "oides" to "ˈYdiz", "ensis" to "ˈɛnsɪs", "itis" to "ˈITɪs", "ii" to "iˌI",
        "alis" to "ˈAlɪs", "aris" to "ˈɛɹɪs", "atus" to "ˈATəs", "ata" to "ˈATə", "atum" to "ˈATəm", "osus" to "ˈOsəs",
        "osa" to "ˈOsə", "osum" to "ˈOsəm", "anus" to "ˈAnəs", "ana" to "ˈænə", "anum" to "ˈAnəm"
    )
    private val FINAL_SYLLABLES = mapOf(
        "us" to "əs", "um" to "əm", "is" to "ɪs", "es" to "iz", "a" to "ə", "ae" to "i", "i" to "I", "e" to "i", "o" to "O", "u" to "u", "y" to "i",
        "os" to "ɑs", "on" to "ɑn", "ens" to "ɛnz", "ans" to "ænz", "or" to "əɹ", "er" to "əɹ", "ax" to "æks", "ix" to "ɪks", "ex" to "ɛks", "yx" to "ɪks"
    )
    private val DIPHTHONGS = mapOf("ae" to "i", "oe" to "i", "au" to "ɔ", "eu" to "ju", "ai" to "A")
    private val LONG = mapOf('a' to "A", 'e' to "i", 'i' to "I", 'y' to "I", 'o' to "O", 'u' to "u")
    private val SHORT = mapOf('a' to "æ", 'e' to "ɛ", 'i' to "ɪ", 'y' to "ɪ", 'o' to "ɑ", 'u' to "ʌ")
    private val BEFORE_R = mapOf('a' to "ɑ", 'e' to "ɜ", 'i' to "ɜ", 'y' to "ɜ", 'o' to "ɔ", 'u' to "ɜ")
    private val CONSONANT_PAIRS = mapOf("sch" to "sk", "ch" to "k", "ph" to "f", "th" to "θ", "rh" to "ɹ", "qu" to "kw")
    private val SILENT_ONSETS = listOf("ps" to "s", "pt" to "t", "pn" to "n", "ct" to "t", "gn" to "n", "mn" to "n", "x" to "z")

    private val LATIN_LAST_WORD = Regex("""(?:a|us|um|is|ae|i|ii|ensis|oides|ens|ans|or|ax|ix|ex|es|on|er)$""")
    private val BINOMIAL = Regex("""^([A-Z][a-z]+|[A-Z]\.)(?: ×)? ([a-z]{3,})(?: ([a-z]{3,}))?$""")
    private val GENUS_ONLY = Regex("""^[A-Z][a-z]{2,}$""")
    private val EPITHET_ONLY = Regex("""^[a-z]{3,}$""")
    private val LATIN_WORD = Regex("""[A-Za-z]{4,}""")
    val TAXONOMIC_RANK = Regex("""\b[A-Z][a-z]+(?:idae|inae|aceae|oidea|oideae|iformes)\b""")

    /** What a page has told us about the names it uses, so that later shorthand can be recognized. */
    class Vocabulary(val genera: Set<String>, val epithets: Set<String>, val isTaxonPage: Boolean)

    fun vocabularyOf(root: Element, title: String): Vocabulary {
        val genera = mutableSetOf<String>()
        val epithets = mutableSetOf<String>()
        val isTaxonPage = root.selectFirst(".biota") != null
        root.select("i, em").forEach { element ->
            BINOMIAL.find(element.text().spaced())?.let { match ->
                if (!match.groupValues[1].endsWith(".")) genera.add(match.groupValues[1])
                epithets.addAll(match.groupValues.drop(2).filter { it.isNotEmpty() })
            }
        }
        if (isTaxonPage) {
            title.split(" ").firstOrNull()?.let { genera.add(it) }
        }
        return Vocabulary(genera, epithets, isTaxonPage)
    }

    /** The words of the page's scientific names and Latin phrases, in lower case. */
    fun latinWordsIn(root: Element, title: String): Set<String> {
        val vocabulary = vocabularyOf(root, title)
        val phrases = root.select("i, em, [lang=la]").mapNotNull { element ->
            element.text().spaced().takeIf { element.attr("lang") == "la" || isScientificName(it, vocabulary) }
        }
        return phrases.flatMap { phrase -> LATIN_WORD.findAll(phrase).map { it.value.lowercase() } }.toSet()
    }

    fun isScientificName(text: String, vocabulary: Vocabulary): Boolean {
        BINOMIAL.find(text)?.let { match ->
            val genusIsKnown = match.groupValues[1] in vocabulary.genera || match.groupValues[1].endsWith(".")
            return vocabulary.isTaxonPage && match.groupValues[1] in vocabulary.genera || genusIsKnown || LATIN_LAST_WORD.containsMatchIn(text.substringAfterLast(' '))
        }
        return when {
            GENUS_ONLY.matches(text) -> text in vocabulary.genera
            EPITHET_ONLY.matches(text) -> text in vocabulary.epithets
            else -> false
        }
    }

    fun knownSounds(word: String): String? = KNOWN_WORDS[word]

    fun hasRankEnding(word: String) = RANK_ENDINGS.any { word.length > it.first.length + 1 && word.endsWith(it.first) }

    /** The sounds of a lower-case Latin word, worked out from its spelling. */
    fun soundsOf(word: String): String {
        KNOWN_WORDS[word]?.let { return it }
        var letters = word.filter { it in 'a'..'z' }
        SILENT_ONSETS.firstOrNull { letters.startsWith(it.first) && letters.length > it.first.length + 1 }?.let {
            // Written the way it sounds, so the rest of the rules can go on from there.
            letters = it.second + letters.drop(it.first.length)
        }
        ENDINGS.firstOrNull { letters.length > it.first.length && letters.endsWith(it.first) }?.let { (ending, sounds) ->
            val stem = letters.dropLast(ending.length)
            val syllables = syllabify(stem)
            val leftover = trailingConsonants(syllables)
            val main = if (PRIMARY in sounds) syllables.size else syllables.lastIndex
            if (syllables.isEmpty() && PRIMARY !in sounds) return@let
            return Ipa.flap(sound(syllables, main, ending = ending, leftover = leftover) + consonants(leftover, ending[0], isStart = syllables.isEmpty()) + sounds)
        }
        val syllables = syllabify(letters)
        if (syllables.isEmpty()) return consonants(letters, null, isStart = true)
        val last = syllables.last()
        val finalSounds = FINAL_SYLLABLES[last.vowel + last.coda].takeIf { syllables.size > 1 }
        val main = when {
            syllables.size <= 2 -> 0
            syllables[syllables.size - 2].isHeavy -> syllables.size - 2
            else -> syllables.size - 3
        }
        return Ipa.flap(if (finalSounds == null) sound(syllables, main) else {
            sound(syllables, main, count = syllables.lastIndex) + onset(syllables, syllables.lastIndex) + finalSounds
        })
    }

    private class Syllable(val onset: String, val vowel: String, var coda: String) {
        val isHeavy get() = coda.isNotEmpty() || vowel in DIPHTHONGS
    }

    /** Before an ending, the stem's last consonants start the ending's syllable instead of closing the stem's. */
    private fun trailingConsonants(syllables: MutableList<Syllable>): String {
        val last = syllables.lastOrNull() ?: return ""
        if (last.vowel.isEmpty()) {
            syllables.removeAt(syllables.lastIndex)
            return last.onset
        }
        val moving = splitCluster(last.coda).second
        last.coda = last.coda.dropLast(moving.length)
        return moving
    }

    private fun syllabify(word: String): MutableList<Syllable> {
        val syllables = mutableListOf<Syllable>()
        var onset = ""
        var i = 0
        while (i < word.length) {
            val run = word.substring(i).takeWhile { it !in VOWELS }.let { if (it.endsWith("q") && word.getOrNull(i + it.length) == 'u') it + "u" else it }
            i += run.length
            val isEnd = i >= word.length
            if (syllables.isEmpty()) {
                onset = run
            } else if (isEnd) {
                syllables.last().coda = run
            } else {
                val (staying, moving) = splitCluster(run)
                syllables.last().coda = staying
                onset = moving
            }
            if (isEnd) {
                if (syllables.isEmpty()) syllables.add(Syllable(run, "", ""))
                break
            }
            val pair = word.substring(i).take(2)
            val isDiphthong = pair in DIPHTHONGS && !(pair == "eu" && word.substring(i) == "eus")
            val vowel = if (isDiphthong) pair else word[i].toString()
            syllables.add(Syllable(onset, vowel, ""))
            i += vowel.length
        }
        return syllables
    }

    /** Which consonants close a syllable and which start the next one. */
    private fun splitCluster(run: String): Pair<String, String> {
        val units = consonantUnits(run)
        if (units.size <= 1) return "" to run
        val last = units.last()
        val before = units[units.size - 2]
        val together = last in setOf("l", "r") && before in setOf("p", "b", "t", "d", "c", "k", "g", "f", "ph", "th", "ch")
        val moving = if (together) before + last else last
        return run.dropLast(moving.length) to moving
    }

    private fun consonantUnits(run: String): List<String> {
        val units = mutableListOf<String>()
        var i = 0
        while (i < run.length) {
            val unit = CONSONANT_PAIRS.keys.firstOrNull { run.startsWith(it, i) } ?: run[i].toString()
            units.add(unit)
            i += unit.length
        }
        return units
    }

    private fun sound(syllables: List<Syllable>, main: Int, count: Int = syllables.size, ending: String = "", leftover: String = ""): String {
        return (0 until count).joinToString("") { i ->
            val syllable = syllables[i]
            val mark = when {
                i == main -> PRIMARY
                i < main && (main - i) % 2 == 0 && i >= main - 2 -> SECONDARY
                else -> ""
            }
            val next = syllables.getOrNull(i + 1)
            onset(syllables, i) + mark + vowel(syllables, i, mark.isNotEmpty(), ending, leftover) +
                consonants(syllable.coda, next?.let { (it.onset + it.vowel).firstOrNull() } ?: (leftover + ending).firstOrNull(), next = next?.onset ?: leftover)
        }
    }

    private fun onset(syllables: List<Syllable>, i: Int): String {
        val syllable = syllables[i]
        // As in "nasturtium".
        val isHushed = i > 0 && syllable.onset == "t" && syllable.vowel == "i" && syllable.coda.isEmpty() && syllables.getOrNull(i + 1)?.onset?.isEmpty() == true
        return if (isHushed) "ʃ" else consonants(syllable.onset, syllable.vowel.firstOrNull()?.let { if (syllable.vowel in setOf("ae", "oe")) 'e' else it }, isStart = i == 0)
    }

    private fun vowel(syllables: List<Syllable>, i: Int, isStressed: Boolean, ending: String, leftover: String): String {
        val syllable = syllables[i]
        DIPHTHONGS[syllable.vowel]?.let { return if (it == "ju" && syllable.onset.lastOrNull()?.let { c -> c in "lrjs" } == true) "u" else it }
        val letter = syllable.vowel.firstOrNull() ?: return ""
        val next = syllables.getOrNull(i + 1)
        val isLast = next == null
        val meetsVowel = syllable.coda.isEmpty() && if (isLast) ending.isNotEmpty() && leftover.isEmpty() else next.onset.isEmpty()
        if (syllable.coda.startsWith("r")) return if (isStressed || letter == 'o' || letter == 'a') BEFORE_R.getValue(letter) else "ə"
        if (!isStressed) {
            return when {
                meetsVowel -> when (letter) { 'o' -> "O"; 'u' -> "ju"; 'a' -> "A"; else -> "i" }
                syllable.coda.isNotEmpty() -> if (i == 0 && letter in "aeo") SHORT.getValue(letter) else if (letter in "iy") "ɪ" else "ə"
                i == 0 && letter in "ou" -> LONG.getValue(letter)
                letter == 'u' -> "ju"
                else -> "ə"
            }
        }
        if (syllable.coda.isNotEmpty()) return SHORT.getValue(letter)
        if ((next?.onset ?: leftover).startsWith("r") && letter in "ae") return if (letter == 'a') "ɛ" else "ɪ"
        // "Geranium" and "Magnolia" have the long vowel that "Amabilis" doesn't.
        val beforeGlide = (isLast && ending == "ii" || next != null && next.coda.isEmpty() && next.vowel in setOf("i", "e") && syllables.getOrNull(i + 2)?.onset?.isEmpty() == true) && letter !in "iy"
        val isLong = (ending.isEmpty() && syllables.size - i <= 2) || meetsVowel || beforeGlide || letter == 'u'
        return (if (isLong) LONG else SHORT).getValue(letter)
    }

    private fun consonants(run: String, following: Char?, isStart: Boolean = false, next: String? = null): String {
        val units = consonantUnits(run)
        return buildString {
            units.forEachIndexed { i, unit ->
                val after = units.getOrNull(i + 1)?.firstOrNull() ?: following
                val isSoft = after != null && after in "eiy"
                // Doubled letters are said once.
                if (unit.length == 1 && (units.getOrNull(i + 1) ?: next?.take(1)) == unit && !(unit == "c" && following != null && following in "eiy")) return@forEachIndexed
                append(CONSONANT_PAIRS[unit] ?: when (unit) {
                    "c" -> if (isSoft) "s" else "k"
                    "g" -> if (isSoft) "ʤ" else "ɡ"
                    "x" -> if (isStart && i == 0) "z" else "ks"
                    "j" -> "ʤ"
                    "r" -> "ɹ"
                    "q" -> "k"
                    "n" -> if (after != null && after in "gkcqx") "ŋ" else "n"
                    else -> unit
                })
            }
        }
    }

    private fun String.spaced() = replace(' ', ' ').trim()
}
