package org.xdl.ide.visual

import xdl.editor.model.Control

/**
 * The kind of input that a text field takes, by `docs/specs/visual-editor-ux.md` §4. A number field takes the
 * characters of a numeric literal, and a symbol field those of a symbol. No field then sends a character that its
 * literal cannot hold, except the field of a union branch that refines a primitive. That field takes any text (see
 * the `TODO` at `UnionControl` in `NodeEditor.kt`). A [FREE] field takes any text, such as a string's, which is quoted
 * when it is written. The tab writes a value of a property that its type rejects, and the row then shows the
 * diagnostic of the file.
 *
 * It is the plugin's copy of [xdl.editor.presentation.FieldInputKind] (`docs/specs/visual-editor-ux.md` §9).
 */
internal enum class FieldInputKind { INTEGRAL, DECIMAL, SYMBOL, FREE }

/**
 * The input rules of a text field, by its [FieldInputKind]. It is the plugin's copy of
 * [xdl.editor.presentation.FieldInput] (`docs/specs/visual-editor-ux.md` §9).
 */
internal object FieldInput {

    /**
     * The kind of input that a field for [control] takes. With [branch], it is the kind of a field for the union's
     * branch with that label, and [FieldInputKind.FREE] for a label that names no primitive.
     *
     * It compares [branch] with the names of the primitives, where the module's `kindOf` reads
     * [NodeEdits.primitiveBranchControl]. The two give the same kind for every label.
     */
    fun kindOf(control: Control?, branch: String? = null): FieldInputKind = when {
        branch == "Int" -> FieldInputKind.INTEGRAL
        branch == "Float" -> FieldInputKind.DECIMAL
        branch == "Symbol" -> FieldInputKind.SYMBOL
        branch != null -> FieldInputKind.FREE
        control is Control.Number -> if (control.integral) FieldInputKind.INTEGRAL else FieldInputKind.DECIMAL
        control is Control.Text && control.symbol -> FieldInputKind.SYMBOL
        else -> FieldInputKind.FREE
    }

    /**
     * [text] without the characters that a [kind] field does not take. A number keeps its digits, and a decimal also
     * its first point. A number takes no `-`, since neither the schema language nor the configuration language has a
     * negative literal. A symbol keeps the characters of a symbol (`[A-Za-z0-9_.-]`), and not its `:`, which the field
     * does not show.
     */
    fun filtered(kind: FieldInputKind, text: String): String = when (kind) {
        FieldInputKind.FREE -> text
        FieldInputKind.INTEGRAL -> text.filter { it in '0'..'9' }
        FieldInputKind.DECIMAL -> buildString {
            var point = false
            for (c in text) when {
                c in '0'..'9' -> append(c)
                c == '.' && !point -> { append(c); point = true }
            }
        }
        FieldInputKind.SYMBOL -> text.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '.' || it == '-' }
    }
}
