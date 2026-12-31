package org.wikipedia.narration

/**
 * Rewrites written conventions into their spoken form. The voice model reads whatever it is
 * given, so anything a human reader would silently skip or expand has to be resolved here.
 */
object SpeechNormalizer {
    private const val MAX_UTTERANCE_CHARS = 180

    private val IPA_CHARS = "ˈˌːəɪʊʌɔæŋθðʃʒɑɒɛɜɡɹɾʔ"
    private val ABBREVIATIONS = listOf(
        "e.g." to "for example", "i.e." to "that is", "etc." to "et cetera", "et al." to "and others",
        "viz." to "namely", "cf." to "compare", "ca." to "circa", "approx." to "approximately",
        "Dr." to "Doctor", "Mr." to "Mister", "Mrs." to "Missus", "Ms." to "Miz", "Prof." to "Professor",
        "Jr." to "Junior", "Sr." to "Senior", "Gen." to "General", "Lt." to "Lieutenant", "Col." to "Colonel",
        "Sgt." to "Sergeant", "Capt." to "Captain", "Gov." to "Governor", "Sen." to "Senator", "Rep." to "Representative",
        "Rev." to "Reverend", "Mt." to "Mount", "Ft." to "Fort", "vs." to "versus", "Inc." to "Incorporated",
        "Ltd." to "Limited", "Corp." to "Corporation", "Co." to "Company", "Jan." to "January", "Feb." to "February",
        "Aug." to "August", "Sept." to "September", "Oct." to "October", "Nov." to "November", "Dec." to "December"
    )
    private val SPELLED_OUT = listOf(
        "U.S.A." to "U S A", "U.S." to "U S", "U.K." to "U K", "U.N." to "U N", "E.U." to "E U", "D.C." to "D C",
        "Ph.D." to "P H D", "B.C.E." to "B C E", "C.E." to "C E", "B.C." to "B C", "A.D." to "A D"
    )
    private val UNITS = mapOf(
        "km/h" to "kilometers per hour", "mph" to "miles per hour", "km²" to "square kilometers", "km2" to "square kilometers",
        "mi²" to "square miles", "mi2" to "square miles", "sq mi" to "square miles", "m²" to "square meters", "cm²" to "square centimeters",
        "ft²" to "square feet", "km³" to "cubic kilometers", "m³" to "cubic meters", "cm³" to "cubic centimeters", "km" to "kilometers", "cm" to "centimeters",
        "mm" to "millimeters", "nm" to "nanometers", "mi" to "miles", "ft" to "feet", "kg" to "kilograms", "lb" to "pounds",
        "lbs" to "pounds", "mg" to "milligrams", "°C" to "degrees Celsius", "°F" to "degrees Fahrenheit", "kHz" to "kilohertz",
        "MHz" to "megahertz", "GHz" to "gigahertz", "kW" to "kilowatts", "MW" to "megawatts", "GW" to "gigawatts",
        "m" to "meters", "g" to "grams", "kn" to "knots", "hp" to "horsepower", "in" to "inches"
    )
    // Units that are clear without a number right before them, as in "3.5 million km²".
    private val UNITS_ALONE = UNITS.keys.filter { '²' in it || '³' in it } + "km2"
    private const val MAGNITUDES = "thousand|million|billion|trillion"
    private val UNITS_AFTER_MAGNITUDE = UNITS.keys - setOf("m", "g", "in", "mi")
    private val ELEMENTS = ("H He Li Be B C N O F Ne Na Mg Al Si P S Cl Ar K Ca Sc Ti V Cr Mn Fe Co Ni Cu Zn Ga Ge As Se Br Kr Rb Sr Y Zr Nb Mo Tc Ru Rh Pd Ag Cd " +
        "In Sn Sb Te I Xe Cs Ba La Ce Pr Nd Pm Sm Eu Gd Tb Dy Ho Er Tm Yb Lu Hf Ta W Re Os Ir Pt Au Hg Tl Pb Bi Po At Rn Fr Ra Ac Th Pa U Np Pu").split(" ").toSet()
    private val SINGLE_ELEMENT_FORMULAS = setOf("H2", "N2", "O2", "O3", "F2", "Cl2", "Br2", "I2", "P4", "S8")
    private val FORMULA = Regex("""(?<![A-Za-z0-9])(?:[A-Z][a-z]?\d{0,2}|\((?:[A-Z][a-z]?\d{0,2})+\)\d{1,2})+(?![A-Za-z0-9])""")
    private val ION = Regex("""(?<![A-Za-z0-9])([A-Z][a-z]?)([2-4]?)\+(?![A-Za-z0-9+])""")
    private val FORMULA_PART = Regex("""([A-Z][a-z]?)|(\d+)""")
    private const val MAX_LONE_COUNT = 9
    private const val MONTHS = "January|February|March|April|May|June|July|August|September|October|November|December"
    private const val CONVERSION_UNITS = "ft|mi|sq mi|km|km2|km²|m|cm|mm|in|lb|kg|mph|km/h|°F|°C|kn|nmi|acres|ha"
    private val CARDINAL_CONTEXT = "War|Part|Chapter|Apollo|Type|Phase|Vatican|Title|Act|Volume|Book|Class|Mark|Level|Super Bowl|Stage"
    private val FIRST_NAMES = "Elizabeth|Charles|James|Henry|Edward|George|William|Mary|Richard|John|Napoleon|Peter|Catherine|Nicholas|Alexander|Francis|Paul|Philip|Louis|Frederick"
    private val ROMAN = mapOf(
        "II" to 2, "III" to 3, "IV" to 4, "V" to 5, "VI" to 6, "VII" to 7, "VIII" to 8, "IX" to 9, "X" to 10,
        "XI" to 11, "XII" to 12, "XIII" to 13, "XIV" to 14, "XV" to 15, "XVI" to 16, "XVII" to 17, "XVIII" to 18, "XIX" to 19, "XX" to 20,
        "XXI" to 21, "XXII" to 22, "XXIII" to 23
    )
    private val ONES = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven",
        "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val ORDINAL_FIX = mapOf("one" to "first", "two" to "second", "three" to "third", "five" to "fifth",
        "eight" to "eighth", "nine" to "ninth", "twelve" to "twelfth")

    fun toSentences(raw: String): List<String> {
        val text = normalize(raw)
        return splitSentences(text).flatMap { splitLong(it) }.map { it.trim() }.filter { it.any(Char::isLetterOrDigit) }
    }

    fun normalize(raw: String): String {
        var s = raw.replace(' ', ' ').replace(' ', ' ').replace('​'.toString(), "")
        s = removeBracketedNotes(s)
        s = expandFormulas(s)
        s = removeSpokenNoise(s)
        s = expandDates(s)
        s = expandAbbreviations(s)
        s = expandSymbols(s)
        s = expandRomanNumerals(s)
        s = expandUnits(s)
        s = expandNumbers(s)
        return s.replace(Regex("""\s+([,.;:!?])"""), "$1").replace(Regex("""\s{2,}"""), " ").trim()
    }

    /** Anything left in square brackets is an editorial mark: [1], [a], [note 3], [citation needed], [sic]. */
    private fun removeBracketedNotes(input: String): String {
        return input.replace(Regex("""\[[^\[\]]{0,60}]"""), "")
    }

    /** Chemical formulas are spelled out: CO2 is "C O two", and Ca2+ is "C A two plus". */
    private fun expandFormulas(input: String): String {
        val s = input.map { if (it in '₀'..'₉') '0' + (it - '₀') else it }.joinToString("")
        return ION.replace(s) { m ->
            val (symbol, charge) = m.destructured
            if (symbol !in ELEMENTS || (charge.isEmpty() && symbol.length == 1 && symbol !in "HK")) m.value
            else listOf(spell(symbol), charge.takeIf(String::isNotEmpty)?.let { numberToWords(it.toLong()) }, "plus").filterNotNull().joinToString(" ")
        }.replace(FORMULA) { m ->
            val parts = FORMULA_PART.findAll(m.value).toList()
            val symbols = parts.map { it.groupValues[1] }.filter(String::isNotEmpty)
            val counts = parts.map { it.groupValues[2] }.filter(String::isNotEmpty)
            val isFormula = counts.isNotEmpty() && symbols.all { it in ELEMENTS } && (symbols.size > 1 || m.value in SINGLE_ELEMENT_FORMULAS) &&
                // Not COP26: a count that large comes with others.
                (counts.size > 1 || counts.single().toInt() <= MAX_LONE_COUNT)
            if (!isFormula) m.value else parts.joinToString(" ") { part ->
                if (part.groupValues[1].isNotEmpty()) spell(part.value) else numberToWords(part.value.toLong())
            }
        }
    }

    private fun spell(symbol: String) = symbol.uppercase().toList().joinToString(" ")

    private fun removeSpokenNoise(input: String): String {
        var s = input
        // Pronunciation guides, in slashes or brackets.
        s = s.replace(Regex("""/[^/\s][^/]*[$IPA_CHARS][^/]*/"""), "")
        // Written-out pronunciation guides such as (ESH-ə-RIK-ee-ə KOH-lye).
        s = s.replace(Regex("""\s*\([^()]*[$IPA_CHARS][^()]*\)"""), "")
        // Parentheticals in a script the voice can't read, such as (Chinese: 中文; pinyin: ...).
        s = s.replace(Regex("""\([^()]*[Ͱ-ϿЀ-ԯ֐-ۿऀ-෿฀-໿ᄀ-ᇿ　-鿿가-힯][^()]*\)""")) { "" }
        s = s.replace(Regex("""[Ѐ-ԯ֐-ۿऀ-෿฀-໿　-鿿가-힯]+"""), "")
        s = s.replace(Regex("""\blisten\b\s*(?=[;,)])""", RegexOption.IGNORE_CASE), "")
        // Whatever the removals left behind inside parentheses.
        s = s.replace(Regex("""\(\s*[;,:]+\s*"""), "(")
        s = s.replace(Regex("""\s*[;,:]+\s*\)"""), ")")
        s = s.replace(Regex("""\(\s*\)"""), "")
        // Unit conversions are for the eye: "1,737 m (5,699 ft)" is only said once.
        s = s.replace(Regex("""\s*\(\s*[\d,.]+\s*(?:$CONVERSION_UNITS)\b[^()]{0,30}\)"""), "")
        s = s.replace(Regex("""/\s?(sq mi|km2|km²|mi2|mi²)\b""")) { if (it.groupValues[1].startsWith("k")) " per square kilometer" else " per square mile" }
        // A parenthetical is spoken as an aside, which the voice does through commas.
        val parenthetical = Regex("""\s*\(([^()]*)\)""")
        while (parenthetical.containsMatchIn(s)) {
            s = s.replace(parenthetical) { ", ${it.groupValues[1]}," }
        }
        s = s.replace(Regex(""",(\s*,)+"""), ",").replace(Regex(""",\s*([.;:!?])"""), "$1")
        s = s.replace(Regex("""(?<=[a-z])/(?=[A-Za-z])"""), " or ")
        s = s.replace(Regex("""\blit\.\s"""), "literally ")
        return s
    }

    /** "10 December 1815" and "December 10, 1815" are both said as a person would say them. */
    private fun expandDates(input: String): String {
        var s = input.replace(Regex("""\b(\d{1,2}) ($MONTHS)\b""")) { m ->
            "the ${ordinalWord(m.groupValues[1].toLong())} of ${m.groupValues[2]}"
        }
        s = s.replace(Regex("""\b($MONTHS) (\d{1,2})\b(?!,?\d)""")) { m ->
            "${m.groupValues[1]} ${ordinalWord(m.groupValues[2].toLong())}"
        }
        return s
    }

    private fun expandAbbreviations(input: String): String {
        var s = input
        SPELLED_OUT.forEach { (from, to) ->
            // The stop belongs to the sentence when an abbreviation ends one.
            s = s.replace(Regex("""${Regex.escape(from)}(?=\s+[A-Z]|\s*$)""")) { "$to." }
            s = s.replace(Regex("""(?<![A-Za-z])${Regex.escape(from)}""")) { to }
        }
        ABBREVIATIONS.forEach { (from, to) ->
            s = s.replace(Regex("""(?<![A-Za-z])${Regex.escape(from)}""")) { to }
        }
        s = s.replace(Regex("""\bc\.\s?(?=\d)"""), "circa ")
        s = s.replace(Regex("""\bNo\.\s?(?=\d)"""), "number ")
        s = s.replace(Regex("""\bSt\.\s(?=[A-Z])"""), "Saint ")
        s = s.replace(Regex("""\bpp?\.\s?(?=\d)"""), "page ")
        s = s.replace(Regex("""\bb\.\s?(?=\d)"""), "born ")
        s = s.replace(Regex("""\bd\.\s?(?=\d)"""), "died ")
        s = s.replace(Regex("""\bBCE\b"""), "B C E").replace(Regex("""(?<=\d )CE\b"""), "C E")
        s = s.replace(Regex("""\bBC\b"""), "B C").replace(Regex("""\bAD(?= \d)"""), "A D")
        return s
    }

    private fun expandSymbols(input: String): String {
        var s = input
        // Ranges: 1939–1945, 10 December 1815 – 27 November 1852.
        s = s.replace(Regex("""(?<=\d)\s*[–—]\s*(?=\d)"""), " to ")
        s = s.replace(Regex("""(?<=[\dA-Z])\s[–—]\s(?=\S*\d|the [\w-]+ of )"""), " to ")
        s = s.replace(Regex("""\s*—\s*"""), ", ").replace(Regex("""\s–\s"""), ", ")
        s = s.replace(Regex("""(\d)\s*%""")) { "${it.groupValues[1]} percent" }
        s = s.replace(Regex("""([$£€])\s?(\d[\d,.]*)(\s(?:thousand|million|billion|trillion))?""")) {
            val currency = when (it.groupValues[1]) { "$" -> "dollars"; "£" -> "pounds"; else -> "euros" }
            "${it.groupValues[2]}${it.groupValues[3]} $currency"
        }
        s = s.replace("&", " and ").replace("±", " plus or minus ").replace("×", " times ").replace("≈", " about ")
        s = s.replace(Regex("""(^|\s)~(?=\d)"""), "$1about ")
        s = s.replace(Regex("""[*†‡§¶•→←↑↓|]"""), " ")
        s = s.replace(Regex("""["“”«»]"""), "")
        return s
    }

    private fun expandRomanNumerals(input: String): String {
        var s = input.replace(Regex("""\bWorld War I\b"""), "World War One")
        s = s.replace(Regex("""\b($FIRST_NAMES) I\b(?!')""")) { "${it.groupValues[1]} the First" }
        s = s.replace(Regex("""\b($CARDINAL_CONTEXT) ([IVX]{2,5}|V|X)\b""")) { m ->
            ROMAN[m.groupValues[2]]?.let { "${m.groupValues[1]} ${numberToWords(it.toLong())}" } ?: m.value
        }
        s = s.replace(Regex("""\b([A-Z][a-z]+) ([IVX]{2,5}|V|X)\b""")) { m ->
            ROMAN[m.groupValues[2]]?.let { "${m.groupValues[1]} the ${ordinalWord(it.toLong()).replaceFirstChar(Char::uppercase)}" } ?: m.value
        }
        return s
    }

    private fun expandUnits(input: String): String {
        var s = input.replace(Regex("""(\d)[\s-]?(${alternatives(UNITS.keys)})(?![A-Za-z0-9²³])""")) { m ->
            "${m.groupValues[1]} ${UNITS.getValue(m.groupValues[2])}"
        }
        s = s.replace(Regex("""\b($MAGNITUDES) (${alternatives(UNITS_AFTER_MAGNITUDE)})(?![A-Za-z0-9²³])""")) { m ->
            "${m.groupValues[1]} ${UNITS.getValue(m.groupValues[2])}"
        }
        return s.replace(Regex("""(\bper )?(?<![A-Za-z0-9])(${alternatives(UNITS_ALONE)})(?![A-Za-z0-9²³])""")) { m ->
            val unit = UNITS.getValue(m.groupValues[2])
            m.groupValues[1] + if (m.groupValues[1].isEmpty()) unit else unit.removeSuffix("s").replace("feet", "foot")
        }
    }

    private fun alternatives(units: Collection<String>) = units.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }

    private fun expandNumbers(input: String): String {
        // Codes such as O157:H7 and MG1655 are read digit by digit.
        var s = input.replace(Regex("""\b([A-Za-z]{1,4})(\d+)(:)?(?=\b|[A-Z])""")) { m ->
            "${m.groupValues[1]} " + m.groupValues[2].map { ONES[it.digitToInt()] }.joinToString(" ") + " "
        }
        // Decades: 1980s, the '60s.
        s = s.replace(Regex("""\b(1[0-9]|20)([0-9])0s\b""")) { m ->
            val century = numberToWords(m.groupValues[1].toLong())
            val decade = m.groupValues[2].toInt()
            when (decade) {
                0 -> if (m.groupValues[1] == "20") "two thousands" else "$century hundreds"
                else -> "$century ${TENS[decade].replace(Regex("y$"), "ies")}"
            }
        }
        // Ordinals: 21st, 3rd.
        s = s.replace(Regex("""\b(\d{1,3}(?:,\d{3})*)(st|nd|rd|th)\b""")) { ordinalWord(it.groupValues[1].replace(",", "").toLong()) }
        // Decimals and grouped thousands before plain numbers.
        s = s.replace(Regex("""(?<![\d.])(\d{1,3}(?:,\d{3})+)(\.\d+)?(?![\d])""")) { m ->
            numberToWords(m.groupValues[1].replace(",", "").toLong()) + decimalWords(m.groupValues[2])
        }
        s = s.replace(Regex("""(?<![\d.,])(\d+)\.(\d+)(?![\d])""")) { m ->
            numberToWords(m.groupValues[1].toLong()) + decimalWords("." + m.groupValues[2])
        }
        // Years read in pairs; other numbers read in full.
        s = s.replace(Regex("""(?<![\d.,])\d{1,12}(?![\d])""")) { m ->
            val v = m.value.toLong()
            if (m.value.length == 4 && v in 1000..2099) yearWords(v) else numberToWords(v)
        }
        return s
    }

    private fun decimalWords(fraction: String): String {
        if (fraction.isEmpty()) return ""
        return " point " + fraction.drop(1).map { ONES[it.digitToInt()] }.joinToString(" ")
    }

    internal fun yearWords(year: Long): String {
        val hi = year / 100
        val lo = year % 100
        return when {
            year in 2000..2009 -> numberToWords(year)
            lo == 0L -> "${numberToWords(hi)} hundred"
            lo < 10 -> "${numberToWords(hi)} oh ${numberToWords(lo)}"
            else -> "${numberToWords(hi)} ${numberToWords(lo)}"
        }
    }

    internal fun numberToWords(n: Long): String {
        return when {
            n < 20 -> ONES[n.toInt()]
            n < 100 -> TENS[(n / 10).toInt()] + if (n % 10 != 0L) "-${ONES[(n % 10).toInt()]}" else ""
            n < 1000 -> "${ONES[(n / 100).toInt()]} hundred" + if (n % 100 != 0L) " and ${numberToWords(n % 100)}" else ""
            n < 1_000_000 -> scaled(n, 1_000, "thousand")
            n < 1_000_000_000 -> scaled(n, 1_000_000, "million")
            n < 1_000_000_000_000 -> scaled(n, 1_000_000_000, "billion")
            else -> n.toString().map { ONES[it.digitToInt()] }.joinToString(" ")
        }
    }

    private fun scaled(n: Long, unit: Long, name: String): String {
        val rest = n % unit
        val joiner = if (rest in 1..99) " and " else " "
        return "${numberToWords(n / unit)} $name" + if (rest != 0L) "$joiner${numberToWords(rest)}" else ""
    }

    internal fun ordinalWord(n: Long): String {
        val words = numberToWords(n)
        val splitAt = words.indexOfLast { it == ' ' || it == '-' } + 1
        val head = words.substring(0, splitAt)
        val last = words.substring(splitAt)
        val ordinal = ORDINAL_FIX[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
        return head + ordinal
    }

    private fun splitSentences(text: String): List<String> {
        val out = mutableListOf<String>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '.' || c == '!' || c == '?') {
                var end = i + 1
                while (end < text.length && text[end] in "'’)\"") end++
                val atBoundary = end >= text.length || (text[end] == ' ' && text.getOrNull(end + 1)?.let { it.isUpperCase() || it.isDigit() } == true)
                // Initials such as "J. R. R. Tolkien" don't end a sentence.
                val isInitial = c == '.' && i >= 1 && text[i - 1].isUpperCase() && (i < 2 || !text[i - 2].isLetter())
                if (atBoundary && !isInitial) {
                    out.add(text.substring(start, end))
                    start = end
                }
                i = end
            } else {
                i++
            }
        }
        if (start < text.length) out.add(text.substring(start))
        return out
    }

    /** Very long sentences get split at a natural clause break, since the voice degrades on them. */
    private fun splitLong(sentence: String): List<String> {
        if (sentence.length <= MAX_UTTERANCE_CHARS) return listOf(sentence)
        val window = sentence.substring(0, MAX_UTTERANCE_CHARS)
        val cut = listOf(window.lastIndexOf("; "), window.lastIndexOf(": "), window.lastIndexOf(", "), window.lastIndexOf(" and "), window.lastIndexOf(' '))
            .firstOrNull { it > MAX_UTTERANCE_CHARS / 3 } ?: (MAX_UTTERANCE_CHARS - 1)
        return listOf(sentence.substring(0, cut + 1)) + splitLong(sentence.substring(cut + 1).trim())
    }
}
