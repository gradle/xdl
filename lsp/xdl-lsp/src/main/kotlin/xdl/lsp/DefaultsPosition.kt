package xdl.lsp

import xdl.eval.ActivationPath
import xdl.eval.DefaultsCell
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveExtension
import xdl.eval.ExtensibleScope
import xdl.eval.ResolvedType
import xdl.eval.Step

/**
 * The position of a body in the chain of its instance (`docs/specs/composable-defaults-spec.md` §7.2), and the defaults
 * cells that reach it there. A read of a defaults cell by the language server builds its position here, except two
 * hovers that read by type, each with its reason at the read: that of a root head ([HoverProvider]) and that of a
 * preset ([PresetSupport.hoverMarkdown]).
 *
 * A defaults cell is keyed by a head and a path of typed steps, the steps that the rule body walks from its head. An
 * instance carries a chain of steps from its root, and reads the cells of each rule whose head is in that chain. The
 * defaults of a property then depend on its position, and not on the type of its owner. A rule
 * `t { dep { version "1" } }` keys its cell at `(T, [dep:Dep])`, which `forScope(Dep)` does not read.
 *
 * Two things append a step, a third starts a new path, and nothing else changes the position:
 *
 * - a property of a record type appends `(name, record)`, with the record of the selected branch for a union
 *   ([xdl.eval.EffectiveRecord.type]);
 * - an extension activation appends `(block name, extension)`, with the extension that the record of the
 *   [EffectiveExtension] has as its type;
 * - an element of a container, a list element or a map value, has no name, and starts a new path at its record type.
 *   A rule whose head is above the container does not reach into it.
 *
 * The walks that descend the effective tree build the positions. A position costs one small allocation for each body
 * that a walk enters.
 */
internal object DefaultsPosition {

    /**
     * The position of the body of type [type], reached from [enclosing] by the step named [stepName]. A null
     * [enclosing] or [stepName] starts a new path at [type], as at a root of a chain. Such a root is the top-level
     * root, an element of a container, or a `[default]` rule body. A rule body is source, not a projected instance, and
     * its cells are read at its target scope. `docs/specs/composable-defaults-spec.md` §7.2 does not name it a root.
     *
     * It is null when [type] is not an [ExtensibleScope], which no body that a walk reaches is. [cellsReaching] then
     * reads the cells of a type.
     */
    fun bodyAt(enclosing: ActivationPath?, stepName: String?, type: ResolvedType): ActivationPath? {
        val scope = type as? ExtensibleScope ?: return null
        if (enclosing == null || stepName == null) return ActivationPath.of(scope)
        return enclosing + Step(stepName, scope)
    }

    /**
     * The position at the root of a chain at [scope], with an empty path, where a rule headed by [scope] writes its
     * cells. An element of a container and a `[default]` rule body start there.
     */
    fun rootAt(scope: ExtensibleScope): ActivationPath = ActivationPath.of(scope)

    /** The position of the body of the activation [extension], whose step is its block name and its extension. */
    fun bodyAt(enclosing: ActivationPath?, extension: EffectiveExtension): ActivationPath? =
        bodyAt(enclosing, extension.blockName, extension.record.type)

    /**
     * The defaults cells that reach a body at [position], by [DefaultsEnvironment.cellsReaching]. The projection of
     * `:xdl-eval` reads them by the same rule, so that a surface shows the defaults that the evaluation used.
     *
     * Without a [position], it reads the cells of the type [fallbackScope] ([DefaultsEnvironment.forScope]). That read
     * is right at a top-level body, and gives fewer cells anywhere else. A caller has no position when it builds a
     * [FoundNode] outside a walk of the tree.
     */
    fun cellsReaching(
        defaults: DefaultsEnvironment,
        position: ActivationPath?,
        fallbackScope: ExtensibleScope? = null,
    ): Map<String, DefaultsCell> =
        if (position != null) defaults.cellsReaching(position)
        else fallbackScope?.let { defaults.forScope(it) } ?: emptyMap()
}
