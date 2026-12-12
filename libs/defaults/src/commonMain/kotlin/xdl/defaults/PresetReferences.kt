package xdl.defaults

// The check of preset reference visibility in a plugin's named rules (`docs/specs/presets-spec.md` §15.1), with the
// reading of their names and reference sites. They are public for the modules that check a plugin's rules.

import xdl.annotations.StableContract
import xdl.eval.EvalError
import xdl.eval.SchemaRegistry

/**
 * The reference sites of the named rules of [presetInputs], in their bodies and heads, for the check of reference
 * visibility (`docs/specs/presets-spec.md` §15.1). A site is an occurrence whose name is in [tableNames] and names no
 * root, extension or record, since the resolution of a head takes schema names first (§6.1). The composition of the
 * table takes the same occurrences as references, a property named like a preset among them; see the `TODO` at
 * [PresetComposer.referenceSites].
 *
 * The caller passes [tableNames], so that the check of a plugin's rules takes the names of undeclared plugins on its
 * classpath as references too. The check then reports such a reference with the plugin that defines its name. The
 * check leaves a name outside [tableNames] to the evaluation, since such a name is not a site. The evaluation reports
 * it as unknown where it names nothing.
 *
 * It reads the registry only for the schema names, and evaluates no body.
 */
fun presetReferenceSites(
    presetInputs: List<PresetInput>,
    tableNames: Set<String>,
    registry: SchemaRegistry,
): List<PresetReferenceSite> {
    if (tableNames.isEmpty()) return emptyList()
    val headResolver = DefaultsEntryResolver(registry)
    val out = ArrayList<PresetReferenceSite>()
    for (input in presetInputs) {
        for (rule in input.entries) {
            out += PresetComposer.referenceSites(rule.rule, tableNames, headResolver)
        }
    }
    return out
}

/** The names that the named rules of [inputs] declare, each once, in the order of their first declaration. */
@StableContract
fun presetNamesOf(inputs: List<PresetInput>): Set<String> =
    inputs.flatMapTo(LinkedHashSet()) { input -> input.entries.map { it.name } }

/**
 * The errors of the references in [ownPresetInputs], a plugin's own named rules, to presets that the plugin may not
 * reference (`docs/specs/presets-spec.md` §15.1). A reference may name a preset of [allowed], the plugin's own names
 * and the names that the plugins it declares define. [ownerByName] maps each name that the plugin can reach, declared
 * or not, to the plugin that defines it. A reference to a name outside [allowed] that [ownerByName] maps is an error,
 * whose message asks to declare that plugin. The evaluation reports a reference to a name that neither holds as
 * unknown, unless the plugin's own rules declare the name.
 *
 * Each error is located at its reference in [ownDocumentName], since every reference of [ownPresetInputs] is in that
 * document. Every caller gets the message from here, so that each reports a violation in the same words.
 */
@StableContract
fun presetVisibilityViolations(
    ownDocumentName: String,
    ownPresetInputs: List<PresetInput>,
    allowed: Set<String>,
    ownerByName: Map<String, String>,
    registry: SchemaRegistry,
): List<EvalError> {
    if (ownerByName.isEmpty()) return emptyList()
    val allNames = LinkedHashSet(presetNamesOf(ownPresetInputs))
    allNames += ownerByName.keys
    val out = ArrayList<EvalError>()
    for (site in presetReferenceSites(ownPresetInputs, allNames, registry)) {
        if (site.name in allowed) continue
        val owner = ownerByName[site.name] ?: continue // a name of the plugin's own rules, never a violation
        out += EvalError(
            loc = site.loc,
            endLoc = site.endLoc,
            documentName = ownDocumentName,
            message = "preset '${site.name}' is defined by plugin '$owner', which this plugin does not " +
                "declare; add it to plugins [ … ] to reference it",
        )
    }
    return out
}
