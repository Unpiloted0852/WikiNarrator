package org.wikipedia.narration

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** One utterance handed to the voice, and how long to rest after it. */
data class NarrationChunk(
    val text: String,
    val sectionIndex: Int,
    val pauseMillis: Int,
    val blockId: Int = -1,
    val sourceWordIndices: IntArray = IntArray(0)
)

data class ArticleScript(val chunks: List<NarrationChunk>, val sectionTitles: List<String>)

/**
 * Turns an article's mobile-html into what a person reading it aloud would actually say:
 * prose only, in order, without citations, infoboxes, tables, captions, pronunciation guides,
 * or the reference sections at the end.
 */
object ArticleScriptBuilder {
    private const val PAUSE_SENTENCE = 180
    private const val PAUSE_PARAGRAPH = 550
    private const val PAUSE_HEADING = 700
    private const val MAX_READABLE_LIST_ITEMS = 25
    private const val MAX_DIGIT_FRACTION_INVERSE = 3
    private const val READ_BLOCKS = "h2, h3, h4, h5, h6, p, li, blockquote, dd"
    private val WHITESPACE = Regex("""\s+""")

    val REMOVED = listOf(
        "style", "script", "noscript", "meta", "link", "table", "figure", "figcaption", "audio", "video", "img",
        "sup.mw-ref", "sup.reference", "sup.noprint", "sup[typeof*=Cite]", ".mw-ref", ".mw-reflink-text", ".Template-Fact", ".noprint",
        ".reflist", ".references", ".mw-references-wrap", ".refbegin",
        ".infobox", ".navbox", ".vertical-navbox", ".sidebar", ".ambox", ".mbox-small", ".metadata", ".sistersitebox",
        ".hatnote", ".dablink", "[role=note]", ".shortdescription", ".pcs-collapse-table-container",
        ".thumb", ".gallery", ".tmulti", ".tright", ".tleft", ".mw-empty-elt", ".mw-editsection",
        "#pcs-edit-section-title-description", ".pcs-edit-section-link-container", ".pcs-footer", "[id^=pcs-footer-container]",
        ".IPA", ".rt-commentedText", ".ext-phonos", ".haudio", ".unicode.audiolink", "[title='English respelling']", "[title*='Help:IPA']",
        ".geo-inline-hidden", ".geo-nondefault", ".coordinates", "#coordinates", ".mw-kartographer-maplink"
    )

    private val SKIPPED_SECTIONS = setOf(
        "references", "notes", "note", "footnotes", "citations", "sources", "see also", "external links",
        "further reading", "bibliography", "selected bibliography", "works cited", "cited sources", "explanatory notes",
        "general and cited sources", "notes and references", "references and notes", "gallery", "image gallery"
    )

    /** [respellLatin] is for voices that need scientific names spelled out the English way. */
    fun build(title: String, html: String, respellLatin: Boolean = true): ArticleScript {
        return build(title, Jsoup.parse(html), respellLatin)
    }

    private fun build(title: String, doc: Document, respellLatin: Boolean): ArticleScript {
        doc.select(".mwe-math-element, .texhtml").forEach { it.replaceWith(org.jsoup.nodes.TextNode(mathAsSpeech(it))) }
        val vocabulary = LatinNames.vocabularyOf(doc, title)
        REMOVED.forEach { doc.select(it).remove() }

        val chunks = mutableListOf<NarrationChunk>()
        val sections = mutableListOf<String>()
        var skippingLevel = Int.MAX_VALUE

        sections.add(title)
        val spokenTitle = if (respellLatin && LatinNames.isScientificName(title, vocabulary)) LatinNames.respellPhrase(title) else title
        addUtterances(chunks, title, spokenTitle, 0, PAUSE_HEADING, doc.selectFirst("h1")?.blockId() ?: -1)

        val root = doc.body().selectFirst("#pcs") ?: doc.body()
        root.select(READ_BLOCKS).forEach { element ->
            val heading = element.headingLevel()
            if (heading != null) {
                val text = element.text().trim()
                if (heading <= skippingLevel) {
                    skippingLevel = Int.MAX_VALUE
                }
                if (text.lowercase() in SKIPPED_SECTIONS) {
                    skippingLevel = heading
                }
                if (skippingLevel == Int.MAX_VALUE && text.isNotEmpty()) {
                    if (heading == 2) {
                        sections.add(text)
                    }
                    addBlock(chunks, element, vocabulary.takeIf { respellLatin }, sections.lastIndex, PAUSE_HEADING)
                }
            } else if (skippingLevel == Int.MAX_VALUE && element.isReadableBlock() && element.looksLikeProse()) {
                addBlock(chunks, element, vocabulary.takeIf { respellLatin }, sections.lastIndex, PAUSE_PARAGRAPH)
            }
        }
        return ArticleScript(chunks, sections)
    }

    private fun addBlock(chunks: MutableList<NarrationChunk>, block: Element, vocabulary: LatinNames.Vocabulary?, section: Int, endPause: Int) {
        val pageText = block.text()
        val spokenText = if (vocabulary == null) pageText else {
            LatinNames.respellIn(block, vocabulary)
            LatinNames.TAXONOMIC_RANK.replace(block.text()) { LatinNames.respellWord(it.value) }
        }
        addUtterances(chunks, pageText, spokenText, section, endPause, block.blockId())
    }

    private fun addUtterances(chunks: MutableList<NarrationChunk>, pageText: String, spokenText: String, section: Int, endPause: Int, blockId: Int) {
        val sentences = SpeechNormalizer.toSentences(spokenText)
        val sentenceWords = sentences.map { it.split(WHITESPACE) }
        val sourceIndices = WordTiming.alignToSource(sentenceWords.flatten(), pageText.split(WHITESPACE))
        var consumed = 0
        sentences.forEachIndexed { i, sentence ->
            val wordCount = sentenceWords[i].size
            chunks.add(NarrationChunk(
                sentence,
                section,
                if (i == sentences.lastIndex) endPause else PAUSE_SENTENCE,
                blockId,
                sourceIndices.copyOfRange(consumed, consumed + wordCount)
            ))
            consumed += wordCount
        }
    }

    private fun Element.blockId() = attr(NarrationHighlighter.BLOCK_ATTRIBUTE).toIntOrNull() ?: -1

    private fun Element.headingLevel(): Int? {
        return tagName().takeIf { it.length == 2 && it[0] == 'h' }?.get(1)?.digitToIntOrNull()
    }

    private fun Element.isReadableBlock(): Boolean {
        // Nested blocks are read through their own element, so only leaves are taken here.
        if (parents().any { it.tagName() in setOf("li", "blockquote", "dd") }) {
            return false
        }
        if (tagName() == "li") {
            val list = parent() ?: return false
            return list.children().size <= MAX_READABLE_LIST_ITEMS && list.parents().none { it.tagName() == "nav" }
        }
        return true
    }

    /** Chart data and similar leftovers come through as a block that's mostly digits. */
    private fun Element.looksLikeProse(): Boolean {
        val text = text()
        return text.count(Char::isDigit) * MAX_DIGIT_FRACTION_INVERSE <= text.length
    }

    private fun mathAsSpeech(element: Element): String {
        val alt = element.selectFirst("img")?.attr("alt").orEmpty()
            .ifEmpty { element.selectFirst("annotation")?.text().orEmpty() }
            .ifEmpty { element.text() }
            .replace(Regex("""\{\\displaystyle\s*(.*)\}"""), "$1")
            .replace(Regex("""\\[a-zA-Z]+|[{}]"""), " ")
            .trim()
        return if (alt.length in 1..3 && alt.all { it.isLetterOrDigit() }) alt else "a formula"
    }
}
