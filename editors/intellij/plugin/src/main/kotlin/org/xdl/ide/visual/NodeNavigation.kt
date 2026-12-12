package org.xdl.ide.visual

import xdl.editor.model.Location
import xdl.editor.model.Node

/**
 * Where Go to Declaration starts from a row (`docs/specs/visual-editor-ux.md` §3a). For a name that the file writes,
 * it starts where the Go to Declaration of the text editor starts for that name. The two then give the same
 * declaration.
 *
 * It is the plugin's copy of [xdl.editor.presentation.NodeNavigation] (`docs/specs/visual-editor-ux.md` §9), without
 * its `knownDeclaration`.
 */
internal object NodeNavigation {

    /** The start of Go to Declaration for a row. */
    sealed interface Declaration {
        /**
         * A name that the file writes. The tab asks the server what the name at [offset] declares
         * (`textDocument/definition`), as the text editor does with the caret there. The server answers with a
         * declaration, such as a property's, an extension's or a record's, a rule head's target, or a preset's entry.
         * It answers with none when the position names no declaration.
         */
        data class AtName(val offset: Int) : Declaration

        /** A name that the file does not write. The tab opens [location], which the model has for the name. */
        data class At(val location: Location) : Declaration
    }

    /**
     * The start of Go to Declaration for [node], or null when the model has no declaration for it:
     *
     * - a rule or a preset entry, at its head, which is the part that resolves;
     * - another node that the file writes, at the start of its written range, where the name is;
     * - a node that the file does not write, at its schema declaration (`declaredAt`);
     * - without a schema declaration, at the source of its value (the defaults rule or the preset), the only other
     *   declaration that the model has.
     */
    fun declaration(node: Node): Declaration? {
        node.rule?.let { return Declaration.AtName(it.headRange.start) }
        node.written?.let { return Declaration.AtName(it.start) }
        node.declaredAt?.let { return Declaration.At(it) }
        node.source?.at?.let { return Declaration.At(it) }
        return null
    }
}
