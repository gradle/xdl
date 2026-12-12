package xdl.format

/**
 * The layout of a [Doc] as text, for a line width of [width] columns. A [Renderer] serves one thread, since its calls
 * of [fits] share one worklist.
 *
 * [render] takes each node at most once from a worklist of `(indent, mode, doc)` entries. Before it sets the mode of a
 * group, a call of [fits] walks the body of the group. [render] then walks each node at most once, and the call of
 * [fits] for each group around it walks the node at most once more. A call of [fits] stops when its texts take more
 * columns than are left. When each group starts with a text, at most `width + 1` calls of [fits] reach one node. The
 * work is then linear in the size of the document.
 */
internal class Renderer(private val width: Int) {

    /**
     * The worklist of [fits], which each call clears first, since a call that returns early leaves nodes in it. It
     * holds no mode and no indent, unlike the worklist of [render], since [fits] measures only a flat layout, which has
     * no line break.
     *
     * Deliberate: the worklist is a field that each call reuses, and not a local of [fits], so that [fits] allocates
     * no deque for each [Doc.Group]. The calls of [fits] do not overlap, since it does not call itself.
     */
    private val fitsStack = ArrayDeque<Doc>()

    /** The text of [doc]. No line of it ends in a space or a tab, except a line inside a [Doc.Verbatim]. */
    fun render(doc: Doc): String {
        val out = StringBuilder()
        var col = 0
        val work: ArrayDeque<Triple<Int, Mode, Doc>> = ArrayDeque()
        work.addLast(Triple(0, Mode.Flat, doc))

        while (work.isNotEmpty()) {
            val (indent, mode, d) = work.removeLast()
            when (d) {
                is Doc.Empty -> {}
                is Doc.Text -> {
                    out.append(d.s)
                    col += d.s.length
                }
                is Doc.Verbatim -> {
                    out.append(d.s)
                    val lastNl = d.s.lastIndexOf('\n')
                    col = if (lastNl < 0) col + d.s.length else d.s.length - lastNl - 1
                }
                is Doc.Concat -> {
                    work.addLast(Triple(indent, mode, d.right))
                    work.addLast(Triple(indent, mode, d.left))
                }
                is Doc.Nest -> work.addLast(Triple(indent + d.indent, mode, d.body))
                is Doc.Line -> {
                    breakLine(out, indent)
                    col = indent
                }
                is Doc.Softline -> {
                    if (mode == Mode.Flat) {
                        out.append(' ')
                        col += 1
                    } else {
                        breakLine(out, indent)
                        col = indent
                    }
                }
                is Doc.Softbreak -> {
                    if (mode == Mode.Break) {
                        breakLine(out, indent)
                        col = indent
                    }
                }
                is Doc.FlatAlt -> {
                    val choice = if (mode == Mode.Flat) d.flat else d.broken
                    work.addLast(Triple(indent, mode, choice))
                }
                is Doc.Group -> {
                    val groupMode = if (fits(width - col, d.body)) Mode.Flat else Mode.Break
                    work.addLast(Triple(indent, groupMode, d.body))
                }
            }
        }
        rtrimLastLine(out)
        return out.toString()
    }

    /**
     * Writes a line break and the [indent] of the next line.
     *
     * Deliberate: the renderer strips the trailing whitespace at each line break and at the end of [render], not in a
     * pass over the text afterwards. Such a pass would also strip the spaces before a newline inside a [Doc.Verbatim],
     * which are part of the value of a string.
     */
    private fun breakLine(out: StringBuilder, indent: Int) {
        rtrimLastLine(out)
        out.append('\n')
        repeat(indent) { out.append(' ') }
    }

    private fun rtrimLastLine(out: StringBuilder) {
        var end = out.length
        while (end > 0 && (out[end - 1] == ' ' || out[end - 1] == '\t')) end--
        if (end < out.length) out.setLength(end)
    }

    /**
     * Whether [doc], the body of a [Doc.Group], fits flat in the [available] columns left on its line. It measures a
     * nested group flat too, although [render] sets its form when it reaches it. It measures only the body, and not
     * what follows the group on its line. A [Doc.Line], or a [Doc.Verbatim] that spans lines, does not fit.
     */
    private fun fits(available: Int, doc: Doc): Boolean {
        if (available < 0) return false
        var remaining = available
        val stack = fitsStack
        stack.clear()
        stack.addLast(doc)
        while (stack.isNotEmpty()) {
            val d = stack.removeLast()
            when (d) {
                is Doc.Empty -> {}
                is Doc.Text -> {
                    remaining -= d.s.length
                    if (remaining < 0) return false
                }
                is Doc.Verbatim -> {
                    if ('\n' in d.s) return false
                    remaining -= d.s.length
                    if (remaining < 0) return false
                }
                is Doc.Concat -> {
                    stack.addLast(d.right)
                    stack.addLast(d.left)
                }
                is Doc.Nest -> stack.addLast(d.body)
                is Doc.Line -> return false
                is Doc.Softline -> {
                    remaining -= 1
                    if (remaining < 0) return false
                }
                is Doc.Softbreak -> {}
                is Doc.FlatAlt -> stack.addLast(d.flat)
                is Doc.Group -> stack.addLast(d.body)
            }
        }
        return true
    }

    private enum class Mode { Flat, Break }
}

internal fun render(doc: Doc, width: Int = Formatter.DEFAULT_WIDTH): String = Renderer(width).render(doc)
