package xdl.lsp

import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.InlayHintLabelPart
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range

/**
 * The commands that the parts of an inlay hint carry: [GOTO], which navigates through the server, and
 * [SHOW_REFERENCES], which the client runs.
 *
 * Deliberate: a part navigates through [GOTO], and not through `InlayHintLabelPart.location` of LSP 3.17, unless the
 * client asks to keep the location ([linkTo]). LSP4IJ's `LSPInlayHintsProvider` navigates by a command only. The
 * server answers [GOTO] with `window/showDocument`, which a client runs, at the cost of one more exchange per
 * click.
 *
 * Deliberate: the arguments of [GOTO] are five primitives, `[uri, startLine, startChar, endLine, endChar]`, and not a
 * `Location`. A nested object comes back over the wire as a gson `JsonObject`, and in process as a `Map`.
 */
internal object InlayHintCommands {

    const val GOTO = "xdl.gotoLocation"

    /**
     * The command of VS Code that shows a list of locations in a peek of references. The client runs it, and the
     * server never receives it, unlike [GOTO]. Its arguments are
     * `[uri: String, position: Position, locations: List<Location>]`, the convention of VS Code
     * (microsoft/vscode-languageserver-node#555). LSP4IJ registers its
     * `ShowReferencesAction` under the same id, which reads the locations at index 2.
     *
     * The arguments are objects, and not the primitives of [gotoArgs], since the server never decodes them.
     */
    const val SHOW_REFERENCES = "editor.action.showReferences"

    /** The arguments of [GOTO] for [location]. */
    fun gotoArgs(location: Location): List<Any> = listOf(
        location.uri,
        location.range.start.line,
        location.range.start.character,
        location.range.end.line,
        location.range.end.character,
    )

    /** The arguments of [GOTO]. */
    data class GotoArgs(val uri: String, val range: Range)

    /** The arguments of a [GOTO] command, in either shape of [JsonArgs], or null for a list of another shape. */
    fun parseGotoArgs(arguments: List<Any?>?): GotoArgs? {
        if (arguments == null || arguments.size != 5) return null
        val uri = JsonArgs.readString(arguments[0]) ?: return null
        val startLine = JsonArgs.readInt(arguments[1]) ?: return null
        val startChar = JsonArgs.readInt(arguments[2]) ?: return null
        val endLine = JsonArgs.readInt(arguments[3]) ?: return null
        val endChar = JsonArgs.readInt(arguments[4]) ?: return null
        return GotoArgs(uri, Range(Position(startLine, startChar), Position(endLine, endChar)))
    }
}

/**
 * Makes this part navigate to [target]: through its `location` when [preserveLocations], with no exchange with the
 * server, and through [InlayHintCommands.GOTO] otherwise. Every part of a hint that navigates is set here, so that
 * all navigate alike ([InlayHintCommands]).
 */
internal fun InlayHintLabelPart.linkTo(target: Location, preserveLocations: Boolean) {
    if (preserveLocations) {
        location = target
    } else {
        command = Command(target.uri, InlayHintCommands.GOTO, InlayHintCommands.gotoArgs(target))
    }
}
