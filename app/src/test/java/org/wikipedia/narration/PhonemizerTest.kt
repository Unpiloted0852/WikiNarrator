package org.wikipedia.narration

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.hamcrest.CoreMatchers.equalTo
import org.hamcrest.MatcherAssert.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Uses the real dictionaries, so it's skipped until scripts/fetch_narration_model.sh has been run. */
class PhonemizerTest {
    private lateinit var phonemizer: Phonemizer

    @Before
    fun setUp() {
        val assets = listOf("src/main/assets/narration_kitten", "app/src/main/assets/narration_kitten").map(::File).firstOrNull { File(it, "lexicon.tsv").exists() }
        assumeTrue(assets != null)
        val config = Json.parseToJsonElement(File(assets, "g2p_config.json").readText()).jsonObject
        val guesser = SpellingGuesser(File(assets, "g2p.safetensors").readBytes(), config.getValue("grapheme_chars").jsonPrimitive.content, config.getValue("phoneme_chars").jsonPrimitive.content)
        phonemizer = Phonemizer(PronunciationLexicon(File(assets, "lexicon.tsv").readBytes()), guesser)
    }

    private fun say(text: String, page: PagePronunciations = PagePronunciations()) = phonemizer.phonemize(text.split(' '), page).joinToString(" ")

    @Test
    fun everydayWords() {
        assertThat(say("The eagle, a bird."), equalTo("ði ˈiɡəl, ɐ bˈɜɹd."))
        assertThat(say("They record a record."), equalTo("ðˌA ɹəkˈɔɹd ɐ ɹˈɛkəɹd."))
    }

    @Test
    fun formulasAndNames() {
        assertThat(say("C O two"), equalTo("sˈi ˈO tˈu"))
        assertThat(say("Nguyễn"), equalTo("wˈɪn"))
    }

    @Test
    fun wordsInNoDictionaryAreGuessed() {
        assertThat(say("Caenorhabditis").isNotEmpty(), equalTo(true))
    }

    @Test
    fun thePageDecidesFirst() {
        val page = PagePronunciations(mapOf("lovelace" to "lˈʌvlɪs"), setOf("canis", "rosa"))
        assertThat(say("Lovelace's Canis", page), equalTo("lˈʌvlɪsᵻz kˈAnɪs"))
        assertThat(say("Rosaceae"), equalTo("ɹOzˈAsiˌi"))
    }
}
