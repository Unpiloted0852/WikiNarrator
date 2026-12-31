package org.wikipedia.narration

import java.text.Normalizer

/** How words are said in one article: from the page itself, and which of its words are scientific Latin. */
data class PagePronunciations(val given: Map<String, String> = emptyMap(), val latinWords: Set<String> = emptySet())

/**
 * Turns text into the sounds the Kitten voices read. This follows the English side of Misaki
 * (Apache License 2.0), which the voices were trained with, so that they hear what they expect:
 * dictionary, then endings such as -s and -ing, then CMUdict and a guess from the spelling. Misaki tells "a record" from "to record" with a language model; here a few rules about
 * the neighboring words do.
 */
class Phonemizer(private val lexicon: PronunciationLexicon, private val guesser: SpellingGuesser) {
    private class Token(val text: String, var sounds: String? = null)

    /** What follows a word: null at a pause, otherwise whether the next sound is a vowel. */
    private class Following(var startsWithVowel: Boolean? = null, var isTo: Boolean = false)

    /** The sounds of each of [words], in order, with any punctuation attached. */
    fun phonemize(words: List<String>, page: PagePronunciations = PagePronunciations()): List<String> {
        val result = arrayOfNulls<String>(words.size)
        val following = Following()
        for (i in words.indices.reversed()) {
            result[i] = pronounce(words, i, following, page).replace('ɾ', 'T').replace('ʔ', 't').replace("g", "ɡ")
        }
        return result.map { it.orEmpty() }
    }

    private fun pronounce(words: List<String>, index: Int, following: Following, page: PagePronunciations): String {
        val word = Normalizer.normalize(words[index].replace('‘', '\'').replace('’', '\''), Normalizer.Form.NFKC)
        val start = word.indexOfFirst { it.isLetterOrDigit() || it == '\'' }
        if (start < 0) {
            val pause = if (word.all { it in "-–—" }) "—" else word.filter { it in PUNCTUATION }
            if (pause.isNotEmpty()) following.startsWithVowel = null
            return pause
        }
        val end = word.indexOfLast { it.isLetterOrDigit() || it == '\'' } + 1
        val core = word.substring(start, end)
        val leading = word.substring(0, start).filter { it in PUNCTUATION }
        val trailing = word.substring(end).filter { it in PUNCTUATION }
        if (trailing.isNotEmpty()) following.startsWithVowel = null

        val tag = guessTag(words, index)
        val sounds = pageSounds(core, page) ?: dictionarySounds(core, tag, following)
        note(sounds, following)
        following.isTo = core == "to" || core == "To"
        return leading + sounds + trailing
    }

    private fun note(sounds: String, following: Following) {
        sounds.firstOrNull { it in VOWELS || it in CONSONANTS }?.let { following.startsWithVowel = it in VOWELS }
    }

    private fun pageSounds(core: String, page: PagePronunciations): String? {
        val lower = core.lowercase()
        val stem = lower.removeSuffix("'s")
        val sounds = page.given[stem]
            ?: stem.takeIf { it in page.latinWords || LatinNames.TAXONOMIC_RANK.matches(core.removeSuffix("'s")) }?.let(::latinSounds)
            ?: return null
        return if (stem == lower) sounds else withS(sounds)
    }

    private fun latinSounds(word: String): String {
        return LatinNames.knownSounds(word)
            ?: lexicon.checked(word)?.let { choose(it, NOUN, null) }?.takeIf { !LatinNames.hasRankEnding(word) }
            ?: lexicon.large(word)?.takeIf { !LatinNames.hasRankEnding(word) }
            ?: LatinNames.soundsOf(word)
    }

    private fun dictionarySounds(core: String, tag: String, following: Following): String {
        val tokens = SUBTOKEN.findAll(core).map { Token(it.value) }.toList()
        if (tokens.isEmpty()) return ""
        var left = 0
        var right = tokens.size
        // The longest run ending at the right that a dictionary knows, then the same for what's left of it.
        while (left < right) {
            val run = tokens.subList(left, right)
            val sounds = if (run.any { it.sounds != null }) null else lookUpWord(run.joinToString("") { it.text }, tag, following)
            if (sounds != null) {
                run.forEach { it.sounds = "" }
                run[0].sounds = sounds
                note(sounds, following)
                right = left
                left = 0
            } else if (left + 1 < right) {
                left++
            } else {
                right--
                left = 0
                if (tokens[right].sounds == null) {
                    if (!tokens[right].text.all { it in JUNK }) return fallback(core)
                    tokens[right].sounds = ""
                }
            }
        }
        return join(core, tokens)
    }

    private fun join(core: String, tokens: List<Token>): String {
        val kinds = core.filter { it !in JUNK }.map { if (it.isLetter()) 0 else if (it.isDigit()) 1 else 2 }.toSet()
        if (kinds.size > 1 || '/' in core) {
            return tokens.mapNotNull { it.sounds?.takeIf(String::isNotEmpty) }.joinToString(" ")
        }
        // A compound such as "white-headed" keeps one main stress.
        val spoken = tokens.filter { !it.sounds.isNullOrEmpty() }
        if (spoken.size == 2 && spoken[0].text.length == 1) {
            spoken[1].sounds = stress(spoken[1].sounds!!, -0.5)
        } else if (spoken.size >= 2 && spoken.count { PRIMARY in it.sounds!! } > (spoken.size + 1) / 2) {
            spoken.sortedWith(compareBy({ PRIMARY in it.sounds!! }, { weight(it.sounds!!) })).take(spoken.size / 2)
                .forEach { it.sounds = stress(it.sounds!!, -0.5) }
        }
        return tokens.joinToString("") { it.sounds.orEmpty() }
    }

    private fun weight(sounds: String) = sounds.sumOf { if (it in "AIOQWYʤʧ") 2L else 1L }

    private fun lookUpWord(word: String, tag: String, following: Following): String? {
        val capStress = if (word == word.lowercase()) null else if (word == word.uppercase()) 2.0 else 0.5
        specialCase(word, tag, capStress, following)?.let { return it }
        var known = word
        val lower = word.lowercase()
        if (word.length > 1 && word.all { it.isLetter() || it == '\'' } && word != lower && (tag != NAME || word.length > 7) &&
            !lexicon.isKnown(word) && (word == word.uppercase() || word.drop(1) == lower.drop(1)) &&
            (lexicon.isKnown(lower) || withEnding(lower, tag, capStress, following) != null)) {
            known = lower
        }
        return when {
            isKnown(known) -> lookUp(known, tag, capStress, following)
            known.endsWith("s'") && isKnown(known.dropLast(2) + "'s") -> lookUp(known.dropLast(2) + "'s", tag, capStress, following)
            known.endsWith("'") && isKnown(known.dropLast(1)) -> lookUp(known.dropLast(1), tag, capStress, following)
            else -> withEnding(known, tag, capStress, following)
        }
    }

    private fun specialCase(word: String, tag: String, capStress: Double?, following: Following): String? {
        val lower = word.lowercase()
        return when {
            word == "%" -> lookUp("percent", tag, null, following)
            word == "&" -> lookUp("and", tag, null, following)
            word == "+" -> lookUp("plus", tag, null, following)
            word == "@" -> lookUp("at", tag, null, following)
            '.' in word.trim('.') && word.all { it == '.' || it.isLetter() } && word.split('.').maxOf { it.length } < 3 -> spellOut(word)
            lower == "a" -> if (tag == ARTICLE) "ɐ" else "ˈA"
            word == "am" -> if (following.startsWithVowel == null || (capStress ?: 0.0) > 0) lexicon.checked("am") else "ɐm"
            lower == "an" && word != "AN" -> "ɐn"
            word == "I" && tag == PRONOUN -> "ˌI"
            word == "to" || word == "To" -> when (following.startsWithVowel) {
                null -> lexicon.checked("to")
                true -> "tʊ"
                false -> "tə"
            }
            word == "in" || word == "In" -> if (following.startsWithVowel == null) "ˈɪn" else "ɪn"
            word == "the" || word == "The" || word == "THE" -> if (following.startsWithVowel == true) "ði" else "ðə"
            lower == "used" -> choose(lexicon.checked("used") ?: return null, if (tag == PAST && following.isTo) PAST else "DEFAULT", null)
            else -> null
        }
    }

    private fun spellOut(word: String): String? {
        val letters = word.filter(Char::isLetter).map { lexicon.checked(it.uppercase()) ?: return null }
        if (letters.isEmpty()) return null
        val sounds = stress(letters.joinToString(""), 0.0)
        val last = sounds.lastIndexOf(SECONDARY)
        return if (last < 0) sounds else sounds.replaceRange(last, last + 1, PRIMARY.toString())
    }

    private fun isKnown(word: String): Boolean {
        return when {
            lexicon.isKnown(word) -> true
            word.isEmpty() || !word.all { it in 'a'..'z' || it in 'A'..'Z' } -> false
            word.length == 1 -> true
            word == word.uppercase() && lexicon.checked(word.lowercase()) != null -> true
            else -> word.drop(1) == word.drop(1).uppercase()
        }
    }

    private fun lookUp(original: String, tag: String, wordStress: Double?, following: Following?): String? {
        var word = original
        var isName = false
        if (word == word.uppercase() && lexicon.checked(word) == null) {
            word = word.lowercase()
            isName = tag == NAME
        }
        val listed = lexicon.checked(word) ?: if (isName) null else lexicon.large(word)
        val sounds = listed?.let { choose(it, tag, following) }
        if (sounds == null || (isName && PRIMARY !in sounds)) {
            spellOut(word)?.let { return it }
        }
        return sounds?.let { stress(it, wordStress) }
    }

    /** Words said differently as different parts of speech are listed as "DEFAULT=...|VERB=...". */
    private fun choose(listed: String, tag: String, following: Following?): String? {
        if ('=' !in listed) return listed
        val options = listed.split('|').associate { it.substringBefore('=') to it.substringAfter('=') }
        if (following != null && following.startsWithVowel == null) options["None"]?.let { return it.ifEmpty { null } }
        val parent = when {
            tag.startsWith("VB") -> VERB
            tag.startsWith("NN") -> NOUN
            else -> tag
        }
        return (options[tag] ?: options[parent] ?: options["DEFAULT"])?.ifEmpty { null }
    }

    private fun withEnding(word: String, tag: String, wordStress: Double?, following: Following): String? {
        fun stem(text: String, stemStress: Double?) = lookUp(text, tag, stemStress, following)
        if (word.length >= 3 && word.endsWith("s")) {
            val base = when {
                !word.endsWith("ss") && isKnown(word.dropLast(1)) -> word.dropLast(1)
                (word.endsWith("'s") || (word.length > 4 && word.endsWith("es") && !word.endsWith("ies"))) && isKnown(word.dropLast(2)) -> word.dropLast(2)
                word.length > 4 && word.endsWith("ies") && isKnown(word.dropLast(3) + "y") -> word.dropLast(3) + "y"
                else -> null
            }
            base?.let { stem(it, wordStress) }?.let { return withS(it) }
        }
        if (word.length >= 4 && word.endsWith("d")) {
            val base = when {
                !word.endsWith("dd") && isKnown(word.dropLast(1)) -> word.dropLast(1)
                word.length > 4 && word.endsWith("ed") && !word.endsWith("eed") && isKnown(word.dropLast(2)) -> word.dropLast(2)
                else -> null
            }
            base?.let { stem(it, wordStress) }?.let { return withEd(it) }
        }
        if (word.length >= 5 && word.endsWith("ing")) {
            val base = when {
                word.length > 5 && isKnown(word.dropLast(3)) -> word.dropLast(3)
                isKnown(word.dropLast(3) + "e") -> word.dropLast(3) + "e"
                word.length > 5 && DOUBLED_ING.containsMatchIn(word) && isKnown(word.dropLast(4)) -> word.dropLast(4)
                else -> null
            }
            base?.let { stem(it, wordStress ?: 0.5) }?.let { return withIng(it) }
        }
        return null
    }

    private fun withS(stem: String): String = when (stem.lastOrNull()) {
        null -> stem
        in "ptkfθ" -> stem + "s"
        in "szʃʒʧʤ" -> stem + "ᵻz"
        else -> stem + "z"
    }

    private fun withEd(stem: String): String = when {
        stem.isEmpty() -> stem
        stem.last() in "pkfθʃsʧ" -> stem + "t"
        stem.last() == 'd' -> stem + "ᵻd"
        stem.last() != 't' -> stem + "d"
        stem.length > 1 && stem[stem.length - 2] in FLAPPABLE -> stem.dropLast(1) + "ɾᵻd"
        else -> stem + "ᵻd"
    }

    private fun withIng(stem: String): String {
        return if (stem.length > 1 && stem.last() == 't' && stem[stem.length - 2] in FLAPPABLE) stem.dropLast(1) + "ɾɪŋ" else stem + "ɪŋ"
    }

    private fun fallback(text: String): String {
        val plain = Normalizer.normalize(text.map { UNDECOMPOSED[it] ?: it.toString() }.joinToString(""), Normalizer.Form.NFKD)
            .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        return PIECE.findAll(plain).map { piece ->
            if (piece.value[0].isDigit()) piece.value.map { unlisted(DIGITS[it.digitToInt()]) }.joinToString(" ")
            else unlisted(piece.value.trim('\'', '-', '.'))
        }.filter(String::isNotEmpty).joinToString(" ")
    }

    private fun unlisted(word: String): String {
        if (word.isEmpty()) return ""
        RESPOKEN[word.lowercase()]?.let { return it }
        lexicon.cmu(word)?.let { return it }
        if (word.endsWith("'s")) lexicon.cmu(word.dropLast(2))?.let { return withS(it) }
        if ('-' in word) return word.split('-').filter(String::isNotEmpty).joinToString(" ") { unlisted(it) }
        return guesser.guess(word)
    }

    /** Misaki's stress levels: 2 and 1 raise a word's stress, 0.5 and 0 add a light one, below 0 lowers it. */
    private fun stress(sounds: String, level: Double?): String {
        val unstressed = PRIMARY !in sounds && SECONDARY !in sounds
        return when {
            level == null -> sounds
            level == -1.0 || (level in -0.5..0.0 && PRIMARY in sounds) -> sounds.replace(SECONDARY.toString(), "").replace(PRIMARY, SECONDARY)
            unstressed && sounds.none { it in VOWELS } -> sounds
            unstressed && level in 0.0..1.0 -> Ipa.stressVowels(SECONDARY + sounds)
            unstressed && level > 1 -> Ipa.stressVowels(PRIMARY + sounds)
            level >= 1 && PRIMARY !in sounds -> sounds.replace(SECONDARY, PRIMARY)
            else -> sounds
        }
    }

    private fun guessTag(words: List<String>, index: Int): String {
        fun plain(i: Int) = words.getOrNull(i)?.trim { !it.isLetterOrDigit() && it != '\'' }?.lowercase()
        fun pauseAfter(i: Int) = words.getOrNull(i)?.lastOrNull()?.let { it in PUNCTUATION } != false
        val word = words[index].trim { !it.isLetterOrDigit() }
        val lower = word.lowercase()
        val previous = if (pauseAfter(index - 1)) null else plain(index - 1)
        val next = if (pauseAfter(index)) null else plain(index + 1)
        if (lower == "a") {
            val isLetter = word == "A" && (index > 0 && previous != null || next == null || next.length == 1)
            return if (isLetter || next == null) NOUN else ARTICLE
        }
        if (word == "I") return if (next?.length == 1 && previous?.length == 1) NAME else PRONOUN
        if (word.length > 1 && word == word.uppercase()) return NAME
        if (lower == "used") return if (previous == null || previous in BE || previous.endsWith("ly")) PAST_PARTICIPLE else PAST
        if (word[0].isUpperCaseSafe() && index > 0 && !pauseAfter(index - 1)) return NAME
        return partOfSpeech(lower, previous, next, plain(index - 2))
    }

    private fun Char.isUpperCaseSafe() = isLetter() && isUpperCase()

    private fun partOfSpeech(word: String, previous: String?, next: String?, beforePrevious: String?): String {
        val before = if (previous != null && previous.endsWith("ly") && beforePrevious != null) beforePrevious else previous
        if (word == "read" || word == "wound") {
            return when (before) {
                in BE, in HAVE -> PAST_PARTICIPLE
                in BEFORE_VERB -> VERB
                in BEFORE_NOUN -> NOUN
                else -> PAST
            }
        }
        if (word == "that") return if (next != null && previous in BEFORE_DEMONSTRATIVE && next !in AFTER_VERB && next !in SUBJECTS) DETERMINER else "IN"
        if (word in MOSTLY_NOUNS) return if (before in BEFORE_VERB && before !in NEGATIONS) VERB else if (word in ADJECTIVES) "ADJ" else NOUN
        return when {
            before in BEFORE_VERB || (before == "that" && word in MOSTLY_VERBS) -> VERB
            before in BEFORE_NOUN || before?.endsWith("'s") == true -> if (next != null && next !in AFTER_NOUN && (!next.endsWith("s") || next.endsWith("ies"))) adjectiveOrNoun(word) else NOUN
            before in SUBJECTS || word in MOSTLY_VERBS -> VERB
            next in AFTER_VERB && before != null && before !in AFTER_NOUN -> VERB
            before == "and" || before == "or" -> if (next in AFTER_VERB) VERB else NOUN
            else -> NOUN
        }
    }

    private fun adjectiveOrNoun(word: String) = if (word.endsWith("ate") || word in ADJECTIVES) "ADJ" else NOUN

    companion object {
        private const val PRIMARY = 'ˈ'
        private const val SECONDARY = 'ˌ'
        private const val VOWELS = "AIOQWYaiuæɑɒɔəɛɜɪʊʌᵻ"
        private const val CONSONANTS = "bdfhjklmnpstvwzðŋɡɹɾʃʒʤʧθ"
        private const val FLAPPABLE = "AIOWYiuæɑəɛɪɹʊʌ"
        private const val PUNCTUATION = ";:,.!?—…"
        private const val JUNK = "',-._‘’/"
        private const val NOUN = "NOUN"
        private const val VERB = "VERB"
        private const val NAME = "NNP"
        private const val ARTICLE = "DT"
        private const val DETERMINER = "DT"
        private const val PRONOUN = "PRP"
        private const val PAST = "VBD"
        private const val PAST_PARTICIPLE = "VBN"

        private val SUBTOKEN = Regex("""^'+|\p{Lu}(?=\p{Lu}\p{Ll})|(?:^-)?(?:\d?[,.]?\d)+|[-_]+|'{2,}|\p{L}*?(?:'\p{L})*?\p{Ll}(?=\p{Lu})|\p{L}+(?:'\p{L})*|[^-_\p{L}'\d]|'+$""")
        private val PIECE = Regex("""\d+|[A-Za-z'.-]+""")
        private val DOUBLED_ING = Regex("""([bcdgklmnprstvxz])\1ing$|cking$""")
        private val DIGITS = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
        private val UNDECOMPOSED = mapOf('ø' to "o", 'Ø' to "O", 'ß' to "ss", 'æ' to "ae", 'Æ' to "AE", 'œ' to "oe", 'Œ' to "OE",
            'ł' to "l", 'Ł' to "L", 'đ' to "d", 'Đ' to "D", 'ð' to "d", 'þ' to "th", 'Þ' to "Th", 'ı' to "i")

        // Where the dictionaries' version isn't how most Americans say the name.
        private val RESPOKEN = mapOf("nguyen" to "wˈɪn")

        private val BE = setOf("be", "been", "being", "is", "are", "was", "were", "am", "isn't", "wasn't", "weren't", "aren't")
        private val HAVE = setOf("has", "have", "had", "having")
        private val BEFORE_VERB = setOf("to", "will", "would", "can", "could", "may", "might", "must", "shall", "should", "cannot", "can't",
            "won't", "wouldn't", "couldn't", "shouldn't", "do", "does", "did", "don't", "doesn't", "didn't", "not", "helped", "help", "let")
        private val SUBJECTS = setOf("he", "she", "it", "they", "we", "you", "i", "who", "which", "that", "also", "often", "then", "never")
        private val BEFORE_NOUN = setOf("a", "an", "the", "this", "that", "these", "those", "its", "his", "her", "their", "our", "my", "your",
            "of", "in", "for", "with", "by", "on", "from", "at", "into", "no", "some", "any", "each", "every", "many", "several", "such",
            "as", "between", "under", "through", "during", "without", "two", "three", "four", "first", "second", "other", "new")
        private val AFTER_VERB = setOf("the", "a", "an", "its", "his", "her", "their", "them", "him", "it", "themselves", "itself", "this", "these")
        private val AFTER_NOUN = setOf("of", "in", "and", "or", "is", "are", "was", "were", "to", "for", "with", "by", "on", "from", "at", "that",
            "which", "as", "has", "have", "had", "can", "may", "will", "would", "into", "between", "such", "but", "than", "the", "a", "an")
        private val BEFORE_DEMONSTRATIVE = setOf("of", "in", "at", "by", "on", "for", "from", "after", "before", "during", "since", "with", "and")
        private val NEGATIONS = setOf("not", "don't", "doesn't", "didn't")
        private val MOSTLY_NOUNS = setOf("close", "closer", "present", "desert", "deserts", "minute", "perfect", "absent", "frequent")
        private val MOSTLY_VERBS = setOf("consist", "consists", "proceeds", "produce", "live", "lives", "convert", "converts", "attribute")
        private val ADJECTIVES = setOf("live", "close", "closer", "minute", "perfect", "present", "absent", "frequent", "invalid", "compact")
    }
}
