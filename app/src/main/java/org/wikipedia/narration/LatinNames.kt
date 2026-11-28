package org.wikipedia.narration

import org.jsoup.nodes.Element

/**
 * The voice reads spelling, not phonemes, so it needs Latin rewritten the way English speakers
 * would spell it out: "Canis lupus" becomes "kay-niss loo-pus". Pronunciation follows the
 * traditional English reading of scientific names. Stress can't be marked, because the voice
 * spells out capitals letter by letter.
 */
object LatinNames {
    private const val VOWELS = "aeiouy"
    private const val STOPS = "pbtdckg"
    private const val LIQUIDS = "lr"

    private val KNOWN_WORDS = mapOf(
        "homo" to "hoe-moe", "sapiens" to "say-pee-enz", "rex" to "reks", "coli" to "koe-lie",
        "canis" to "kay-niss", "felis" to "fee-liss", "lupus" to "loo-pus", "catus" to "kay-tus",
        "escherichia" to "esh-uh-rik-ee-uh", "quercus" to "kwer-kus", "robur" to "roe-ber", "alba" to "al-buh",
        "tyrannosaurus" to "tie-ran-uh-sor-us", "familiaris" to "fuh-mil-ee-air-iss", "drosophila" to "druh-soff-uh-luh",
        "melanogaster" to "mel-uh-no-gas-ter", "elegans" to "el-uh-ganz", "ursus" to "er-sus", "arctos" to "ark-toss",
        "panthera" to "pan-thuh-ruh", "leo" to "lee-oh", "tigris" to "tie-griss", "pinus" to "pie-nus"
    )

    private val ENDINGS = listOf(
        "oideae" to "oy-dee-ee", "oides" to "oy-deez", "ensis" to "en-siss", "iformes" to "ih-for-meez", "aceae" to "ay-see-ee",
        "idae" to "ih-dee", "inae" to "eye-nee", "oidea" to "oy-dee-uh", "ii" to "ee-eye",
        "ens" to "enz", "ans" to "anz", "ae" to "ee", "us" to "us", "um" to "um", "is" to "iss", "es" to "eez"
    )

    private val DIPHTHONGS = mapOf("ae" to "ee", "oe" to "ee", "au" to "aw", "eu" to "yoo", "ei" to "ay")
    private val SILENT_ONSETS = listOf("ps" to "s", "pt" to "t", "pn" to "n", "ct" to "t", "gn" to "n", "mn" to "n")
    private val LATIN_LAST_WORD = Regex("""(?:a|us|um|is|ae|i|ii|ensis|oides|ens|ans|or|ax|ix|ex|es|on|er)$""")
    private val BINOMIAL = Regex("""^([A-Z][a-z]+|[A-Z]\.)(?: ×)? ([a-z]{3,})(?: ([a-z]{3,}))?$""")
    private val GENUS_ONLY = Regex("""^[A-Z][a-z]{2,}$""")
    private val EPITHET_ONLY = Regex("""^[a-z]{3,}$""")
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

    fun respellIn(block: Element, vocabulary: Vocabulary) {
        block.select("i, em, [lang=la]").forEach { element ->
            val text = element.text().spaced()
            if (element.attr("lang") == "la" || isScientificName(text, vocabulary)) {
                element.text(respellPhrase(text))
            }
        }
    }

    fun isScientificName(text: String, vocabulary: Vocabulary): Boolean {
        BINOMIAL.find(text)?.let { match ->
            val genusIsKnown = match.groupValues[1] in vocabulary.genera || match.groupValues[1].endsWith(".")
            return vocabulary.isTaxonPage || genusIsKnown || LATIN_LAST_WORD.containsMatchIn(text.substringAfterLast(' '))
        }
        return when {
            GENUS_ONLY.matches(text) -> text in vocabulary.genera
            EPITHET_ONLY.matches(text) -> text in vocabulary.epithets
            else -> false
        }
    }

    fun respellPhrase(phrase: String): String {
        return phrase.split(" ").joinToString(" ") { word ->
            // A shortened genus such as the "E." in "E. coli" is read as a letter.
            if (word.endsWith(".") || word.none(Char::isLetter)) word else respellWord(word)
        }
    }

    fun respellWord(word: String): String {
        val lower = word.lowercase()
        KNOWN_WORDS[lower]?.let { return it }
        ENDINGS.firstOrNull { (ending, _) -> lower.length > ending.length + 1 && lower.endsWith(ending) }?.let { (ending, sound) ->
            return joinParts(respellStem(lower.dropLast(ending.length), hasFollowingSyllable = true), sound)
        }
        return respellStem(lower, hasFollowingSyllable = false)
    }

    private fun joinParts(stem: String, ending: String): String {
        return if (stem.isEmpty()) ending else "$stem-$ending"
    }

    private fun respellStem(stem: String, hasFollowingSyllable: Boolean): String {
        val syllables = syllabify(stem)
        return syllables.mapIndexed { index, syllable ->
            val isLast = index == syllables.lastIndex && !hasFollowingSyllable
            val isWordStart = index == 0
            soundOf(syllable, isWordStart, isLast)
        }.joinToString("-")
    }

    private fun syllabify(word: String): List<String> {
        val syllables = mutableListOf<String>()
        var current = StringBuilder()
        var i = 0
        while (i < word.length) {
            current.append(word[i])
            val isVowel = word[i] in VOWELS
            if (isVowel) {
                if (word.substring(i).take(2) in DIPHTHONGS) {
                    i++
                    current.append(word[i])
                }
                val next = i + 1
                var consonants = 0
                while (next + consonants < word.length && word[next + consonants] !in VOWELS) consonants++
                val isFinalRun = next + consonants >= word.length
                when {
                    isFinalRun -> {
                        current.append(word.substring(next))
                        i = word.length
                    }
                    consonants <= 1 -> {
                        syllables.add(current.toString())
                        current = StringBuilder()
                    }
                    else -> {
                        val cluster = word.substring(next, next + consonants)
                        val keepTogether = cluster.length == 2 && (cluster[0] in STOPS && cluster[1] in LIQUIDS || cluster in setOf("ch", "ph", "th", "qu", "rh"))
                        val staying = if (keepTogether) 0 else consonants - 1
                        current.append(word.substring(next, next + staying))
                        i += staying
                        syllables.add(current.toString())
                        current = StringBuilder()
                    }
                }
            }
            i++
        }
        if (current.isNotEmpty()) syllables.add(current.toString())
        return syllables
    }

    private fun soundOf(syllable: String, isWordStart: Boolean, isLastSyllable: Boolean): String {
        var s = syllable
        if (isWordStart) {
            SILENT_ONSETS.firstOrNull { s.startsWith(it.first) }?.let { s = it.second + s.drop(it.first.length) }
            if (s.startsWith("x")) s = "z" + s.drop(1)
        }
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val pair = s.substring(i).take(2)
            val c = s[i]
            val next = s.getOrNull(i + 1)
            when {
                pair in DIPHTHONGS -> { out.append(DIPHTHONGS[pair]); i += 2 }
                pair == "ph" -> { out.append("f"); i += 2 }
                pair == "ch" -> { out.append("k"); i += 2 }
                pair == "rh" -> { out.append("r"); i += 2 }
                pair == "qu" -> { out.append("kw"); i += 2 }
                pair == "th" -> { out.append("th"); i += 2 }
                c == 'c' -> { out.append(if (next != null && next in "eiy") "s" else "k"); i++ }
                c == 'g' -> { out.append(if (next != null && next in "eiy") "j" else "g"); i++ }
                c == 'x' -> { out.append("ks"); i++ }
                c in VOWELS -> {
                    val isOpen = i == s.lastIndex
                    out.append(vowelSound(c, isOpen, isLastSyllable))
                    i++
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }

    private fun vowelSound(vowel: Char, isOpen: Boolean, isLastSyllable: Boolean): String {
        return when (vowel) {
            'a' -> if (isOpen) { if (isLastSyllable) "uh" else "ay" } else "a"
            'e' -> if (isOpen) "ee" else "e"
            'i', 'y' -> if (isOpen) { if (isLastSyllable) "eye" else "ee" } else "ih"
            'o' -> if (isOpen) "oh" else "o"
            else -> if (isOpen) "oo" else "uh"
        }
    }

    private fun String.spaced() = replace(' ', ' ').trim()
}
