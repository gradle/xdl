package xdl.editor.presentation

import xdl.editor.model.Control

/**
 * The phase of a text field's draft in the visual editor, relative to the document. The rule is
 * `docs/specs/visual-editor-ux.md` §4. Its phases:
 *
 * - [IDLE]: the field shows the document's value, and takes each new one as it arrives, focused or not. After an
 *   element is added before this one, the row holds the element now before it, since a list's rows are its positions.
 *   The field then shows that element's value.
 * - [TYPING]: the field holds text that the user typed and has not committed. Nothing from the document replaces it.
 * - [SENT]: the field holds text that it committed and sent as an edit, until the edit is applied or refused. Nothing
 *   from the document replaces it either, neither the document's older value nor a model that shows the sent value.
 *   Such a model is not the edit's answer.
 * - [REFUSED]: the field holds text that the planner refused, with the refusal's reason at the row. The text stays
 *   until the user types, which makes it the user's again as in [TYPING], or until the user leaves the field. Leaving
 *   shows the document's value again and clears the refusal. [FieldState.followFile] drops the text too, and nothing
 *   else drops it while the user is in the field.
 */
enum class FieldPhase { IDLE, TYPING, SENT, REFUSED }

/**
 * The transitions of a text field's [FieldPhase] (`docs/specs/visual-editor-ux.md` §4). A client's field holds its
 * phase beside its text, and applies what a transition returns, a phase or an [Outcome]. The transitions are pure, so
 * that a test can check each of them.
 */
object FieldState {

    /** The result of a transition: the new [phase], and what the field does besides taking it. */
    data class Outcome(
        val phase: FieldPhase,
        /** Whether the field commits its text, that is, sends it as an edit. */
        val send: Boolean = false,
        /** Whether the field shows the document's value. */
        val sync: Boolean = false,
        /** Whether the field clears the refusal shown at the row, which no longer applies. */
        val clearRefusal: Boolean = false,
    )

    /** Whether a field in [phase] takes the document's new value as it arrives. */
    fun takesFileValue(phase: FieldPhase): Boolean = phase == FieldPhase.IDLE

    /**
     * The phase after the user types the field's text to [text], against the text last committed, [committed]. Text
     * typed back to [committed] leaves the phase as it is, and a refusal stands while its text is there.
     */
    fun typed(phase: FieldPhase, text: String, committed: String): FieldPhase =
        if (text != committed) FieldPhase.TYPING else phase

    /**
     * The outcome of a commit of [text], such as by Enter, a pick, a pause in typing, or leaving with new text. Text
     * equal to the document's value, [fileValue], sends nothing, and the field is idle on it, except while an edit is
     * sent. The field sends other text that differs from [committed], and clears the row's refusal, which is for text
     * that is gone. Text equal to [committed] sends nothing and keeps the phase.
     */
    fun commit(phase: FieldPhase, text: String, committed: String, fileValue: String): Outcome = when {
        // While an edit is sent, the next branch sends text typed back to the document's value. Until the edit is
        // answered, its value is the latest that the user gave.
        text == fileValue && phase != FieldPhase.SENT -> Outcome(FieldPhase.IDLE, sync = true, clearRefusal = phase != FieldPhase.IDLE)
        text != committed -> Outcome(FieldPhase.SENT, send = true, clearRefusal = true)
        else -> Outcome(phase)
    }

    /**
     * The outcome when the focus leaves the field. The field commits new text as by [commit]. A refused field shows
     * the document's value again and clears its refusal. A sent edit waits for its answer. In any other phase, the
     * field shows what the document holds now, which may have changed meanwhile, and clears a refusal still shown
     * (`docs/specs/visual-editor-ux.md` §4).
     */
    fun leave(phase: FieldPhase, text: String, committed: String, fileValue: String): Outcome = when {
        text != committed -> commit(phase, text, committed, fileValue)
        phase == FieldPhase.REFUSED -> Outcome(FieldPhase.IDLE, sync = true, clearRefusal = true)
        phase == FieldPhase.SENT -> Outcome(phase)
        else -> Outcome(FieldPhase.IDLE, sync = true, clearRefusal = true)
    }

    /**
     * The phase after the edit that the field sent is applied. The document then holds its text, and the field is idle
     * on it, unless the user has typed since.
     */
    fun accepted(phase: FieldPhase): FieldPhase =
        if (phase == FieldPhase.SENT) FieldPhase.IDLE else phase

    /**
     * The phase after the edit that the field sent is refused. The text stays, and the refusal shows. A field that the
     * user has typed into since keeps its typing, since the refusal is for text already replaced. The next commit
     * clears the refusal.
     */
    fun refused(phase: FieldPhase): FieldPhase =
        if (phase == FieldPhase.SENT) FieldPhase.REFUSED else phase

    /**
     * The outcome when an undo or Esc drops the field's typing, or when an undo or a redo of the document is coming.
     * The field then shows the document's value.
     */
    fun followFile(): Outcome = Outcome(FieldPhase.IDLE, sync = true, clearRefusal = true)
}

/**
 * The kind of input that a text field takes, by `docs/specs/visual-editor-ux.md` §4. A number field takes the
 * characters of a numeric literal, and a symbol field those of a symbol. No field then sends a character that its
 * literal cannot hold. A [FREE] field takes any text, such as a string's, which [NodeEdits.literal] quotes. What the
 * planner does with a value that its type rejects is in `docs/specs/visual-editor-edits.md` §2.
 */
enum class FieldInputKind { INTEGRAL, DECIMAL, SYMBOL, FREE }

/** The input rules of a text field, by its [FieldInputKind]. */
object FieldInput {

    /**
     * The kind of input that a field for [control] takes. With [branch], it is the kind of a field for the union's
     * branch with that label, and [FieldInputKind.FREE] for a branch that is not a primitive
     * ([NodeEdits.primitiveBranchControl]).
     */
    fun kindOf(control: Control?, branch: String? = null): FieldInputKind =
        when (val c = if (branch != null) NodeEdits.primitiveBranchControl(branch) else control) {
            is Control.Number -> if (c.integral) FieldInputKind.INTEGRAL else FieldInputKind.DECIMAL
            is Control.Text -> if (c.symbol) FieldInputKind.SYMBOL else FieldInputKind.FREE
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
