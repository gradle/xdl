package org.xdl.ide.visual

import java.security.MessageDigest

/** The text edits of a plan (`docs/specs/visual-editor-edits.md` §1), as UTF-16 ranges into the text it is for. */
internal object PlannedEdits {

    /** The replacement of the range from [start] to [end] of the original text with [newText]. */
    data class Edit(val start: Int, val end: Int, val newText: String)

    /** [text] with [edits] applied, each ranged against [text], from the last to the first. */
    fun applyTo(text: String, edits: List<Edit>): String {
        val sorted = sortedFromLast(edits)
        val out = StringBuilder(text)
        sorted.forEach { out.replace(it.start, it.end, it.newText) }
        return out.toString()
    }

    /**
     * [edits] in the order to apply them, from the end of the text.
     *
     * @throws IllegalArgumentException when two edits overlap.
     */
    fun sortedFromLast(edits: List<Edit>): List<Edit> {
        val sorted = edits.sortedWith(compareByDescending<Edit> { it.start }.thenByDescending { it.end })
        sorted.zipWithNext { later, earlier -> require(earlier.end <= later.start) { "overlapping edits: $earlier and $later" } }
        return sorted
    }

    /** The SHA-256 of the UTF-8 bytes of [text], in lowercase hex. A plan names the text it is for by this hash. */
    fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
