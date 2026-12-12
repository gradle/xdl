package xdl.lsp.support

import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.InlayHintKind
import org.eclipse.lsp4j.InsertTextFormat
import org.eclipse.lsp4j.Position
import xdl.lsp.InlayHintProvider

/**
 * One case of a scenario file under `lsp-scenarios/`, as [LspScenarioLoader] reads it: its documents, an optional
 * cursor, and the expectations of the features it checks.
 */
internal data class LspScenario(
    val file: String,
    val name: String,
    val docs: List<LspDoc>,
    val expectedDiagnostics: Map<String, List<Diagnostic>> = emptyMap(),
    /**
     * The position of the `<CURSOR>` mark, which the loader removes from the text of its document, or of the
     * `cursor:` key; null when the case has neither.
     */
    val cursor: ScenarioCursor? = null,
    /**
     * The completion items, in the order the engine returns them; null when the case does not check completion, and
     * empty when it checks that completion offers nothing.
     */
    val expectedCompletions: List<ExpectedCompletion>? = null,
    /**
     * The hover; null when the case does not check hover. The case writes `expectedHover: null` for
     * [ExpectedHover.None], no hover at the cursor.
     */
    val expectedHover: ExpectedHover? = null,
    /** The target of Go to Definition, null and [ExpectedDefinition.None] read as for [expectedHover]. */
    val expectedDefinition: ExpectedDefinition? = null,
    /**
     * The semantic tokens of the case's only document, with absolute positions, before the relative encoding of the
     * protocol; null when the case does not check them.
     */
    val expectedSemanticTokens: List<ExpectedSemanticToken>? = null,
    /** The inlay hints; null when the case does not check them. */
    val inlayHints: ExpectedInlayHints? = null,
    /**
     * A configuration source whose `[default]` rules give the defaults environment that the case's configuration is
     * evaluated against; null for none. It is not one of [docs], so a spec that checks each document does not
     * evaluate it as a configuration of its own.
     */
    val defaults: String? = null,
)

/** A document of an [LspScenario], which the spec opens at [uri]. */
internal data class LspDoc(val uri: String, val text: String)

/** A cursor of an [LspScenario], at [position] in the document at [uri]. */
internal data class ScenarioCursor(val uri: String, val position: Position)

/**
 * An expected completion item. A null field asserts nothing about its part of the item. A flag such as
 * [noDocumentation] asserts that the item has no such part.
 */
internal data class ExpectedCompletion(
    val label: String,
    val kind: CompletionItemKind,
    val detail: String?,
    val insertText: String? = null,
    val insertTextFormat: InsertTextFormat? = null,
    val documentation: String? = null,
    /** Whether to assert that the item has no documentation, from the property's docs or from its type's. */
    val noDocumentation: Boolean = false,
    val sortText: String? = null,
    val labelDetailsDetail: String? = null,
    val labelDetailsDescription: String? = null,
    /** The `newText` of the item's only additional edit, the import line that it adds. */
    val importEdit: String? = null,
    /** Whether to assert that the item has no additional edit, and so adds no import. */
    val noImport: Boolean = false,
    /**
     * The id of the client command that the item carries, such as `editor.action.triggerSuggest`, with which the
     * item of a union-typed property defers its value.
     */
    val command: String? = null,
    /** Whether to assert that the item carries no command. */
    val noCommand: Boolean = false,
)

/**
 * The hover that a case asserts at its cursor: [None] for no hover, or [Some] with its contents and its range, as
 * start line, start character, end line and end character.
 */
internal sealed interface ExpectedHover {
    data object None : ExpectedHover

    data class Some(val contents: String, val range: List<Int>) : ExpectedHover
}

/** The target of Go to Definition that a case asserts at its cursor, with its range given as for [ExpectedHover]. */
internal sealed interface ExpectedDefinition {
    data object None : ExpectedDefinition
    data class Some(val uri: String, val range: List<Int>) : ExpectedDefinition
}

/** An expected semantic token, with an absolute position and the names of its type and modifiers in the legend. */
internal data class ExpectedSemanticToken(
    val line: Int,
    val character: Int,
    val length: Int,
    val type: String,
    val modifiers: List<String> = emptyList(),
)

/** The classes of inlay hints that a case enables, and the hints it asserts. */
internal data class ExpectedInlayHints(
    val classes: Set<InlayHintProvider.Class>,
    val expected: List<ExpectedInlayHint>,
)

/** An expected inlay hint, at a position in the document at [uri]. */
internal data class ExpectedInlayHint(
    val uri: String,
    val line: Int,
    val character: Int,
    val label: String,
    val kind: InlayHintKind?,
)
