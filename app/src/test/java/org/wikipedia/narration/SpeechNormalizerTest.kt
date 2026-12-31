package org.wikipedia.narration

import org.hamcrest.CoreMatchers.containsString
import org.hamcrest.CoreMatchers.equalTo
import org.hamcrest.CoreMatchers.not
import org.hamcrest.MatcherAssert.assertThat
import org.junit.Test

class SpeechNormalizerTest {
    private fun say(s: String) = SpeechNormalizer.normalize(s)

    @Test
    fun citationsAndEditorialMarksAreSilent() {
        assertThat(say("It was built in Rome.[1][23] It fell.[note 4][citation needed]"), equalTo("It was built in Rome. It fell."))
    }

    @Test
    fun pronunciationGuidesAreDropped() {
        val out = say("Lovelace (/ˈlʌvlɪs/ LUV-liss; 10 December 1815) was");
        assertThat(out, not(containsString("ˈ")))
        assertThat(out, not(containsString("/")))
        assertThat(say("Beijing (Chinese: 北京) is big."), equalTo("Beijing is big."))
    }

    @Test
    fun yearsAndRanges() {
        assertThat(say("From 1939–1945."), equalTo("From nineteen thirty-nine to nineteen forty-five."))
        assertThat(say("In 2005 and 1905 and 1800."), equalTo("In two thousand and five and nineteen oh five and eighteen hundred."))
        assertThat(say("The 1980s."), equalTo("The nineteen eighties."))
    }

    @Test
    fun datesAndConversions() {
        assertThat(say("Born 10 December 1815 – 27 November 1852."), equalTo("Born the tenth of December eighteen fifteen to the twenty-seventh of November eighteen fifty-two."))
        assertThat(say("On December 7, 1941, it began."), equalTo("On December seventh, nineteen forty-one, it began."))
        assertThat(say("Peak (1,737 m (5,699 ft)), then."), equalTo("Peak, one thousand seven hundred and thirty-seven meters, then."))
        assertThat(say("Over 44 BC – 15 March 44 BC."), containsString("B C to the fifteenth of March"))
    }

    @Test
    fun numbersUnitsMoney() {
        assertThat(say("It is 12 km long."), equalTo("It is twelve kilometers long."))
        assertThat(say("It cost $5 million."), equalTo("It cost five million dollars."))
        assertThat(say("About 45% of 1,200."), equalTo("About forty-five percent of one thousand two hundred."))
        assertThat(say("The 21st time, 3.14."), equalTo("The twenty-first time, three point one four."))
    }

    @Test
    fun abbreviationsAndNames() {
        assertThat(say("Metals, e.g. iron, etc."), equalTo("Metals, for example iron, et cetera"))
        assertThat(say("After World War II ended."), equalTo("After World War two ended."))
        assertThat(say("Henry VIII and Elizabeth I ruled."), equalTo("Henry the Eighth and Elizabeth the First ruled."))
        assertThat(say("Born c. 1500."), equalTo("Born circa fifteen hundred."))
    }

    @Test
    fun sentencesSplitButNotOnInitials() {
        val out = SpeechNormalizer.toSentences("J. R. R. Tolkien wrote books. He taught at Oxford. Dr. Smith agreed.")
        assertThat(out, equalTo(listOf("J. R. R. Tolkien wrote books.", "He taught at Oxford.", "Doctor Smith agreed.")))
    }

    @Test
    fun scriptDropsNonProseAndReferenceSections() {
        val html = """<html><body><div id="pcs"><section data-mw-section-id="0">
            <div class="hatnote">For other uses, see Foo.</div>
            <table class="infobox"><tr><td>Born 1815</td></tr></table>
            <p><b>Foo</b> is a bar.<sup class="mw-ref reference"><a><span class="mw-reflink-text">[1]</span></a></sup></p>
            <figure><figcaption>A caption</figcaption></figure></section>
            <section data-mw-section-id="1"><h2 class="pcs-edit-section-title">History</h2><p>It began.</p><h3>Early</h3><p>Very early.</p></section>
            <section data-mw-section-id="2"><h2>See also</h2><ul><li>Baz</li></ul></section>
            <section data-mw-section-id="3"><h2>References</h2><h3>Works</h3><p>Smith 2001.</p></section>
            </div></body></html>"""
        val script = ArticleScriptBuilder.build("Foo", html)
        assertThat(script.chunks.map { it.text }, equalTo(listOf("Foo", "Foo is a bar.", "History", "It began.", "Early", "Very early.")))
        assertThat(script.sectionTitles, equalTo(listOf("Foo", "History")))
    }

    @Test
    fun scientificNamesAreFoundButTitlesAreNot() {
        val html = """<html><body><div id="pcs"><table class="infobox biota"></table><section>
            <p>The <i>Canis lupus</i> and <i>Quercus alba</i> differ. <i>C.&nbsp;lupus</i> is one, in <i>Moby Dick</i> and <i>Mammal Species of the World</i>.</p>
            </section></div></body></html>"""
        val script = ArticleScriptBuilder.build("Wolf", html)
        assertThat(script.pronunciations.latinWords, equalTo(setOf("canis", "lupus", "quercus", "alba")))
        assertThat(script.chunks.joinToString(" ") { it.text }, containsString("Canis lupus and Quercus alba"))
    }

    @Test
    fun printedPronunciationsAreUsedForTheWordsTheyBelongTo() {
        val html = """<html><body><div id="pcs"><section>
            <p><b>Augusta Ada King, Countess of Lovelace</b> (<span class="rt-commentedText"><span class="IPA" lang="en-fonipa">/ˈlʌvlɪs/</span></span>), wrote.</p>
            <p><b>Worcestershire sauce</b> (<span class="IPA" lang="en-fonipa">/ˈwʊstərʃər/</span> WUUST-ər-shər) is made in <b>Lyon</b> (<span class="IPA" lang="fr-Latn-fonipa">[ljɔ̃]</span>).</p>
            </section></div></body></html>"""
        val script = ArticleScriptBuilder.build("Ada", html)
        assertThat(script.pronunciations.given["lovelace"], equalTo("lˈʌvlɪs"))
        assertThat(script.pronunciations.given["sauce"] == null, equalTo(true))
        assertThat(script.pronunciations.given["lyon"] == null, equalTo(true))
        assertThat(script.chunks.joinToString(" ") { it.text }, not(containsString("ʌ")))
    }

    @Test
    fun chemicalFormulas() {
        assertThat(say("It emits CO2 and CH4."), equalTo("It emits C O two and C H four."))
        assertThat(say("Water is H₂O, not H2SO4 or Ca(OH)2."), equalTo("Water is H two O, not H two S O four or C A O H two."))
        assertThat(say("Glucose is C6H12O6, and Ca2+ ions carry charge."), equalTo("Glucose is C six H twelve O six, and C A two plus ions carry charge."))
        assertThat(say("O2 levels fell."), equalTo("O two levels fell."))
        assertThat(say("The BBC and NATO met in WWII at COP26."), containsString("The BBC and NATO met"))
    }

    @Test
    fun areasAndVolumes() {
        assertThat(say("It covers 3.5 million km² of land."), equalTo("It covers three point five million square kilometers of land."))
        assertThat(say("About 12 km² or 5 m³."), equalTo("About twelve square kilometers or five cubic meters."))
        assertThat(say("There are 40 people per km²."), equalTo("There are forty people per square kilometer."))
        assertThat(say("It has 21/km2 now."), equalTo("It has twenty-one per square kilometer now."))
        assertThat(say("It is 5 million km away, in 3 million homes."), equalTo("It is five million kilometers away, in three million homes."))
    }

    @Test
    fun codesAndWrittenPronunciationGuides() {
        assertThat(say("Strain O157:H7 and MG1655."), equalTo("Strain O one five seven H seven and MG one six five five."))
        assertThat(say("Coli (ESH-ə-RIK-ee-ə KOH-lye) is common."), equalTo("Coli is common."))
    }

    @Test
    fun latinIsSaidTheEnglishWay() {
        val expected = mapOf("canis" to "kˈAnɪs", "laevis" to "lˈivɪs", "amabilis" to "əmˈæbəlɪs", "felidae" to "fˈɛlɪdˌi", "hominidae" to "hOmˈɪnɪdˌi",
            "passeriformes" to "pˌæsəɹəfˈɔɹmiz", "asteraceae" to "ˌæstəɹˈAsiˌi", "archaeopteryx" to "ˌɑɹkiˈɑptəɹɪks", "magnolia" to "mæɡnˈOliə")
        assertThat(expected.keys.associateWith(LatinNames::soundsOf), equalTo(expected))
    }

    @Test
    fun spokenWordsAlignBackToPageWords() {
        val spoken = "In nineteen thirty-nine the war began.".split(" ")
        val source = "In 1939 the war began.".split(" ")
        val aligned = WordTiming.alignToSource(spoken, source).toList()
        assertThat(aligned[0], equalTo(0))
        assertThat(aligned[3], equalTo(2))
        assertThat(aligned[5], equalTo(4))
    }
}
