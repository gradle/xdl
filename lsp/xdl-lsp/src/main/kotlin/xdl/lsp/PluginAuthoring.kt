package xdl.lsp

import xdl.conventions.JavaNames
import xdl.data.ast.ConfigFile
import xdl.data.ast.ListValue
import xdl.data.ast.StringValue
import xdl.data.ast.SymbolValue
import xdl.defaults.PresetInput
import xdl.defaults.presetNamesOf
import xdl.defaults.presetVisibilityViolations
import xdl.eval.EvalError
import xdl.eval.SchemaRegistry
import xdl.text.SourceMap

/**
 * The checks of a plugin descriptor that the plugin's build makes, made in the editor while the descriptor is written
 * (`docs/specs/presets-spec.md` §15). The plugin's build makes them in `Codegen` of `xdl-plugins`, a module that
 * the language server does not depend on. For the visibility of a preset reference, both call
 * `presetVisibilityViolations` of `:xdl-defaults`. For a `ClassRef`, both call [JavaNames.classRefProblem]. Each check
 * then reports in the same words on both sides.
 *
 * Every function takes parsed input and returns data. `Coordinator` finds and reads the sibling descriptors, and
 * computes which directories a descriptor reaches (`Coordinator.reachableSiblingDescriptors`,
 * `Coordinator.pluginAuthoringResolutionFor`).
 */
internal object PluginAuthoring {

    /** One element of the `plugins` list of a descriptor, with the range of that element and not of the list. */
    data class DeclaredPluginId(val id: String, val loc: Int, val endLoc: Int)

    /**
     * The plugin ids that the `plugins` property of [file]'s first top-level body declares, read as
     * `PluginDescriptor.declaredPluginIds` of `xdl-plugins` reads them. The list is empty when there is no such
     * property or its value is not a list. An element that is not a string literal is skipped. The property is found by
     * its name. Its type, `[String]?`, is not a builtin type, as the types of `defaults` and `presets` are.
     */
    fun declaredPluginIds(file: ConfigFile): List<DeclaredPluginId> =
        (file.bodies.firstOrNull()?.let(ReactionBinding::pluginsProperty)?.value as? ListValue)
            ?.elements?.mapNotNull { (it as? StringValue)?.let { s -> DeclaredPluginId(s.value, s.loc, s.endLoc) } }
            ?: emptyList()

    /**
     * A sibling plugin descriptor that a descriptor reaches, parsed once (`docs/specs/presets-spec.md` §15.1). It is a
     * live `.xdl` in the directory of a `library` selector, or the descriptor of a binary dependency. The manifest
     * names the second by a [DescriptorRef]. `Coordinator.reachableSiblingDescriptors` puts both kinds in one map, and
     * its readers handle both kinds alike.
     */
    data class SiblingDescriptor(
        val pluginId: String,
        /** The URI of its file, so that goto and hover open a file whatever its kind. */
        val documentName: String,
        val file: ConfigFile,
        val sourceMap: SourceMap,
        /** Its named rules. */
        val presetInputs: List<PresetInput>,
        /** Its `plugins` list, from which the transitive closure of the declarations is folded. */
        val declaredIds: List<DeclaredPluginId>,
    )

    /**
     * The errors of the `ClassRef`s in [file]'s `plugin` body that are not Java class names, each at its symbol. The
     * sentence of each is that of [JavaNames.classRefProblem] (`docs/specs/conventions-charter.md` §3.2). The two
     * properties, `implementationClass` and `reactions`, are found by name, since `ClassRef` is a transparent alias of
     * `Symbol`.
     */
    fun classRefProblems(documentName: String, file: ConfigFile): List<EvalError> {
        val plugin = ReactionBinding.pluginBody(file) ?: return emptyList()
        val refs = ArrayList<SymbolValue>()
        (ReactionBinding.implementationClassProperty(plugin)?.value as? SymbolValue)?.let { refs += it }
        (ReactionBinding.reactionsProperty(plugin)?.value as? ListValue)
            ?.elements?.forEach { e -> (e as? SymbolValue)?.let { refs += it } }
        return refs.mapNotNull { ref ->
            JavaNames.classRefProblem(ref.value)?.let {
                EvalError(loc = ref.loc, endLoc = ref.endLoc, documentName = documentName, message = it)
            }
        }
    }

    /**
     * The errors of the references in [ownPresetInputs], the plugin's named rules, that break reference visibility
     * (`docs/specs/presets-spec.md` §15.1). [presetVisibilityViolations] checks them. A reference may name a preset of
     * the plugin or of a plugin in [directDependencies]. [allSiblingNames] maps each name that a reachable sibling
     * defines, declared or not, to its plugin. A reference to a sibling that the plugin does not declare then gets the
     * located visibility error, and not the error of an unknown name.
     */
    fun checkPresetVisibility(
        ownDocumentName: String,
        ownPluginId: String,
        ownPresetInputs: List<PresetInput>,
        directDependencies: Map<String, SiblingDescriptor>,
        allSiblingNames: Map<String, String>,
        registry: SchemaRegistry,
    ): List<EvalError> {
        val allowed = LinkedHashSet(presetNamesOf(ownPresetInputs))
        for (dep in directDependencies.values) allowed += presetNamesOf(dep.presetInputs)
        return presetVisibilityViolations(ownDocumentName, ownPresetInputs, allowed, allSiblingNames, registry)
    }
}
