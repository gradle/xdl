package xdl.playground.app

/**
 * The tab stops of a snippet inserted into an editor, at offsets in the editor's text, and the active stop. [stops]
 * are those of a [ParsedSnippet] whose text starts at the offset [base]. The DOM layer selects the stops and writes the
 * text of a choice, and this class holds only their state.
 */
class SnippetSession(stops: List<TabStop>, base: Int) {
    /** A tab stop at offsets in the editor's text, which [adjust] keeps in step with the edits. */
    class Stop(var start: Int, var end: Int, val choices: List<String> = emptyList()) {
        /** The index in [choices] of the alternative that the stop shows. Only [cycle] changes it. */
        var choiceIdx: Int = 0
    }

    val stops: List<Stop> = stops.map { Stop(base + it.start, base + it.end, it.choices) }
    var idx: Int = 0
        private set

    val current: Stop get() = stops[idx]

    /**
     * The alternative [dir] steps from the alternative that the active stop shows, or null when the stop has fewer than
     * two alternatives. Records it as the alternative that the stop shows. The caller writes it into the text, and
     * calls [adjust] with the change of length. The steps wrap at either end of the alternatives.
     */
    fun cycle(dir: Int): String? {
        val stop = current
        if (stop.choices.size < 2) return null
        stop.choiceIdx = (stop.choiceIdx + dir).mod(stop.choices.size)
        return stop.choices[stop.choiceIdx]
    }

    /** Whether a stop is active after this function moves the active stop by [dir], which is false past either end. */
    fun advance(dir: Int): Boolean {
        idx += dir
        return idx in stops.indices
    }

    /** Shifts the offsets of the stops from [changeAt] on by [delta], the change of length of an edit at [changeAt]. */
    fun adjust(changeAt: Int, delta: Int) {
        for (stop in stops) {
            if (stop.start >= changeAt) stop.start += delta
            if (stop.end >= changeAt) stop.end += delta
        }
    }

    /**
     * Whether the offset [at] of a click is in a stop, from its start to its end, both included. Makes the first such
     * stop the active one. The DOM layer ends the session after a click outside every stop.
     */
    fun retarget(at: Int): Boolean {
        val i = stops.indexOfFirst { at >= it.start && at <= it.end }
        if (i >= 0) idx = i
        return i >= 0
    }
}
