package xdl.editor

import xdl.editor.model.Control
import xdl.editor.model.EditorModel
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.PresetChoice
import xdl.editor.model.Source
import xdl.editor.model.SourceKind

/** The text form of a model, with one line for each node (`docs/specs/visual-editor-model.md` §7, §8.4 and §9). */
object EditorModelDump {

    fun render(model: EditorModel): String {
        // An empty document's model has no root, and offers the roots and root presets that the document can start
        // with (`docs/specs/visual-editor-edits.md` §6.2). The dump writes its roots line also for one root, since the
        // document has no root to show.
        val root = model.root ?: return buildString {
            append(model.state).append('\n')
            if (model.roots.isNotEmpty()) roots(model)
            rootPresets(model)
        }
        return buildString {
            node(root, 0)
            heads(root)
            if (model.roots.size > 1) roots(model)
            rootPresets(model)
        }
    }

    private fun StringBuilder.roots(model: EditorModel) {
        append("roots: ").append(model.roots.joinToString(", ") { r -> r.spelling + (r.displayName?.let { " \"$it\"" } ?: "") }).append('\n')
    }

    /** Writes the root presets line of `docs/specs/visual-editor-model.md` §9. */
    private fun StringBuilder.rootPresets(model: EditorModel) {
        if (model.rootPresets.isNotEmpty()) append("root presets: ").append(presets(model.rootPresets)).append('\n')
    }

    private fun StringBuilder.node(node: Node, depth: Int) {
        val indent = "  ".repeat(depth)
        append(indent).append(head(node)).append("  ").append(node.state)
        when {
            node.branch != null -> append("  = ").append(node.branch).append(node.value?.let { " $it" } ?: "")
            node.value != null -> append("  = ").append(node.value)
        }
        node.source?.let { append("  (").append(label(it)).append(')') }
        detail(node.type.control)?.let { append("  [").append(it).append(']') }
        flags(node).takeIf { it.isNotEmpty() }?.let { append("  {").append(it.joinToString(" ")).append('}') }
        node.restriction?.let { append("  restricted by (").append(label(it)).append(')') }
        node.activatedBy?.let { append("  activated by (").append(label(it)).append(')') }
        if (node.ops.isNotEmpty()) append("  ops: ").append(node.ops.joinToString(", "))
        node.presetApplied?.let { append("  applies '").append(it).append('\'') }
        node.invokedPreset?.let { append("  invokes '").append(it.name).append('\'') }
        append('\n')
        node.docs?.let { docs ->
            val summary = node.summary
            val oneLine = docs.lines().joinToString(" ") { it.trim() }.trim()
            val line = listOfNotNull(summary, "[more]".takeIf { summary != oneLine }).joinToString(" ")
            append(indent).append("  ~ ").append(line).append('\n')
        }
        if (node.presets.isNotEmpty()) append(indent).append("  presets: ").append(presets(node.presets)).append('\n')
        node.diagnostics.forEach { append(indent).append("  ! ").append(it).append('\n') }
        node.warnings.forEach { append(indent).append("  ? ").append(it).append('\n') }
        node.children.forEach { node(it, depth + 1) }
    }

    /**
     * The words in the braces of a line: the plane and the flags of an element (`docs/specs/visual-editor-edits.md`
     * §7.1), and `slot` on a quotation slot.
     */
    private fun flags(node: Node): List<String> = listOfNotNull(
        node.plane?.name?.lowercase(),
        "removable".takeIf { node.removable },
        "restorable".takeIf { node.restorable },
        "slot".takeIf { node.ruleSlot },
    )

    private fun presets(choices: List<PresetChoice>): String =
        choices.joinToString(", ") { p -> p.name + (p.displayName?.let { " \"$it\"" } ?: "") }

    /**
     * Writes one line of head choices for each quotation slot at or under [node] (`docs/specs/visual-editor-model.md`
     * §8.4).
     */
    private fun StringBuilder.heads(node: Node) {
        if (node.ruleSlot) {
            append("heads ").append(node.id).append(": ")
            append(node.heads.joinToString(", ") { h -> "${h.spelling} ${h.kind.name.lowercase()}" + (h.displayName?.let { " \"$it\"" } ?: "") })
            append('\n')
        }
        node.children.forEach { heads(it) }
    }

    private fun head(node: Node): String {
        val name = node.name + (node.displayName?.let { " \"$it\"" } ?: "")
        return when (node.kind) {
            NodeKind.ROOT -> "$name  root ${node.type.label}"
            NodeKind.EXTENSION -> "+$name  extension ${node.type.label}"
            NodeKind.PROPERTY, NodeKind.ELEMENT, NodeKind.ENTRY -> "$name: ${node.type.declared}"
            NodeKind.OP -> "$name  op"
            NodeKind.RULE -> {
                val rule = node.rule!!
                val target = rule.target?.let { t ->
                    " → ${t.kind.name.lowercase()} ${t.qname}" + (t.via?.let { " via '$it'" } ?: "") +
                        (rule.headDisplayName?.let { " \"$it\"" } ?: "")
                } ?: " → ?"
                "$name  ${if (rule.preset != null) "preset" else "rule"} ${rule.head}$target"
            }
        }
    }

    private fun label(source: Source): String = when (source.kind) {
        SourceKind.CONFIG -> "config"
        SourceKind.SCHEMA_DEFAULT -> "schema default"
        SourceKind.USER_DEFAULT -> "${source.layer} default"
        SourceKind.PRESET -> "${source.layer} preset '${source.preset}'"
        SourceKind.COMPOSED -> "composed"
    }

    /** What the line says about [control] beyond the type label, or null for a plain control. */
    private fun detail(control: Control): String? = when (control) {
        is Control.Number -> bounds(control)?.let { if (control.slider) "slider $it" else it }
        is Control.Choice -> "choice " + control.values.joinToString(" ")
        is Control.Text -> listOfNotNull(
            control.pattern?.let { "matches $it" },
            lengthBounds(control),
            control.classRef?.let { r -> "class" + (r.supertype?.let { " <: $it" } ?: "") + (if (r.nestedAllowed) "" else ", top-level") },
        ).joinToString(", ").ifEmpty { null }
        // The line shows a list or map branch's control after its label, as in `[] list`, since a client edits the
        // branch's items with it.
        is Control.Union -> "union " + control.branches.joinToString(" | ") { b ->
            b.label + (b.displayName?.let { " \"$it\"" } ?: "") + (b.control?.let { c -> " " + (detail(c) ?: if (c is Control.MapOf) "map" else "list") } ?: "")
        }
        is Control.ListOf -> detail(control.element)?.let { "list of $it" }
        is Control.MapOf -> detail(control.value)?.let { "map of $it" }
        Control.Bool, Control.Record, Control.Extension -> null
    }

    private fun bounds(n: Control.Number): String? {
        val lo = n.min?.let(::number)
        val hi = n.max?.let(::number)
        return when {
            lo != null && hi != null && n.minInclusive && n.maxInclusive -> "$lo..$hi"
            lo != null && hi != null -> "${if (n.minInclusive) ">=" else ">"} $lo, ${if (n.maxInclusive) "<=" else "<"} $hi"
            lo != null -> "${if (n.minInclusive) ">=" else ">"} $lo"
            hi != null -> "${if (n.maxInclusive) "<=" else "<"} $hi"
            else -> null
        }
    }

    private fun lengthBounds(t: Control.Text): String? = when {
        t.minLength != null && t.maxLength != null -> "length ${t.minLength}..${t.maxLength}"
        t.minLength != null -> "length >= ${t.minLength}"
        t.maxLength != null -> "length <= ${t.maxLength}"
        else -> null
    }

    private fun number(d: Double): String = if (d == kotlin.math.floor(d) && !d.isInfinite()) d.toLong().toString() else d.toString()
}
