package org.wikipedia.narration

/** The page-side half of word highlighting, which marks the spoken word and keeps it on screen. */
object NarrationHighlighter {
    const val BLOCK_ATTRIBUTE = "data-narration-block"
    const val BLOCK_SELECTOR = "h1, h2, h3, h4, h5, h6, p, li, blockquote, dd"

    /**
     * Words are found across a block's visible text with the same exclusions as the narration
     * script, so word N here is word N there. The CSS Highlight API paints the word without
     * touching the DOM, which keeps links, layout, and find-in-page intact.
     */
    private val INSTALL = """
        if (!window.narrationHighlight) { (function() {
            var excluded = ${ArticleScriptBuilder.REMOVED.joinToString(", ").toJsString()};
            var scrollHoldAfterTouchMillis = 6000;
            var lastTouch = 0;
            document.querySelectorAll(${BLOCK_SELECTOR.toJsString()}).forEach(function(element, index) {
                element.setAttribute(${BLOCK_ATTRIBUTE.toJsString()}, index);
            });
            var style = document.createElement('style');
            style.textContent = '::highlight(narration) { background-color: rgba(255, 196, 0, 0.5); }';
            document.head.appendChild(style);
            ['touchstart', 'touchmove'].forEach(function(type) {
                window.addEventListener(type, function() { lastTouch = Date.now(); }, { passive: true });
            });
            function wordsOf(block) {
                var words = [];
                var current = null;
                var walker = document.createTreeWalker(block, NodeFilter.SHOW_TEXT);
                while (walker.nextNode()) {
                    var node = walker.currentNode;
                    if (node.parentElement.closest(excluded)) continue;
                    var text = node.nodeValue;
                    for (var i = 0; i < text.length; i++) {
                        if (/\s/.test(text[i])) {
                            if (current) { words.push(current); current = null; }
                        } else if (current) {
                            current.endNode = node; current.endOffset = i + 1;
                        } else {
                            current = { startNode: node, startOffset: i, endNode: node, endOffset: i + 1 };
                        }
                    }
                }
                if (current) words.push(current);
                return words;
            }
            var cachedBlock = -1;
            var cachedWords = [];
            window.narrationHighlight = function(blockId, wordIndex) {
                if (blockId < 0 || !window.CSS || !CSS.highlights) {
                    if (window.CSS && CSS.highlights) CSS.highlights.delete('narration');
                    return;
                }
                if (blockId !== cachedBlock) {
                    var block = document.querySelector('[' + ${BLOCK_ATTRIBUTE.toJsString()} + '="' + blockId + '"]');
                    cachedWords = block ? wordsOf(block) : [];
                    cachedBlock = blockId;
                }
                var word = cachedWords[Math.min(wordIndex, cachedWords.length - 1)];
                if (!word) return;
                var range = document.createRange();
                range.setStart(word.startNode, word.startOffset);
                range.setEnd(word.endNode, word.endOffset);
                CSS.highlights.set('narration', new Highlight(range));
                if (Date.now() - lastTouch < scrollHoldAfterTouchMillis) return;
                var rect = range.getBoundingClientRect();
                var height = window.innerHeight;
                if (rect.height > 0 && (rect.top < height * 0.2 || rect.bottom > height * 0.6)) {
                    window.scrollBy({ top: rect.top - height * 0.3, behavior: 'smooth' });
                }
            };
        })(); }
    """.trimIndent()

    /** Tags the page's blocks, then returns its HTML so the script can refer back to them. */
    val TAG_BLOCKS_AND_READ_HTML = "$INSTALL; document.documentElement.outerHTML"

    fun highlightScript(cue: NarrationCue?): String {
        return "$INSTALL; window.narrationHighlight(${cue?.blockId ?: -1}, ${cue?.wordIndex ?: 0});"
    }

    private fun String.toJsString() = "'" + replace("\\", "\\\\").replace("'", "\\'") + "'"
}
