package xdl.lsp.json

import xdl.data.ast.headText
import xdl.eval.*
import xdl.json.Json

/**
 * The `xdl.effectiveJson` export: an [EffectiveDefinition] as a JSON tree of its properties, their values and their
 * provenance.
 *
 * It walks the tree that [EffectiveDefinitionDumper] walks, in the same order. It writes the provenance of the dump,
 * [EffectiveProperty.provenance], and not the provenance that [EffectiveViewRenderer] writes for an ambient default.
 * Every label is from [CompositionRendering], [renderTypeName] and [renderPrimitiveLiteral], which the text
 * renderings read too. The export and the texts then name a provenance or a type alike.
 *
 * A composed list or map writes each element with its origin and its op, the `removed` list, the `unmatchedRemoves`
 * list when a `remove` below the configuration drops nothing, the `window` of a seal and its poisons. A property that the evaluation dropped from a partial tree has no node, and the diagnostics report
 * its error.
 */
object EffectiveDefinitionJson {

    fun serialize(definition: EffectiveDefinition): String = definitionNode(definition).render() + "\n"

    private fun definitionNode(def: EffectiveDefinition): Json = exportObj(
        "blockName" to jstr(def.blockName),
        "root" to jstr(def.root.qname.last),
        "properties" to jarr(def.record.properties.map(::propertyNode)),
        "extensions" to jarr(def.record.activeExtensions.map(::extensionNode)),
    )

    private fun extensionNode(ext: EffectiveExtension): Json = jobj(
        "blockName" to jstr(ext.blockName),
        "extension" to jstr((ext.record.type as ResolvedExtension).qname.last),
        "properties" to jarr(ext.record.properties.map(::propertyNode)),
        "extensions" to jarr(ext.record.activeExtensions.map(::extensionNode)),
    )

    private fun propertyNode(property: EffectiveProperty): Json {
        // The declared union is a fact of the schema, and the branch a fact of the value. The node writes both, as the
        // dump does.
        val branch = if (property.type is ResolvedUnion) renderTypeName(property.value.type) else null
        return jobj(
            "name" to jstr(property.name),
            "type" to jstr(renderTypeName(property.type)),
            "branch" to branch?.let(::jstr),
            "provenance" to provenanceJson(property.provenance),
            "value" to valueNode(property.value),
        )
    }

    private fun valueNode(value: EffectiveValue): Json = when (value) {
        is EffectivePrimitive -> primitiveNode(value)
        is EffectiveRecord -> jobj(
            "kind" to jstr("record"),
            "type" to jstr(renderTypeName(value.type)),
            "properties" to jarr(value.properties.map(::propertyNode)),
            "extensions" to jarr(value.activeExtensions.map(::extensionNode)),
        )
        is EffectiveList ->
            if ((value.type as? ResolvedList)?.element == ResolvedDefaultRule) defaultsRulesNode(value)
            else jobj("kind" to jstr("list"), "elements" to jarr(value.elements.map(::valueNode)))
        is EffectiveMap ->
            if ((value.type as? ResolvedMap)?.value == ResolvedDefaultRule) defaultsRuleMapNode(value)
            else jobj(
                "kind" to jstr("map"),
                "entries" to jarr(value.entries.map { entry ->
                    jobj("key" to keyNode(entry.key), "value" to valueNode(entry.value))
                }),
            )
        is EffectiveComposedList -> composedListNode(value)
        is EffectiveComposedMap -> composedMapNode(value)
        is EffectivePoison -> jobj(
            "kind" to jstr("poison"),
            "detail" to jstr(value.detail),
            "contributors" to poisonContributorsJson(value.contributors),
            "escapes" to jarr(value.escapes.map(::jstr)),
        )
        // Deliberate: the arm writes the rule, and does not throw. A rule reaches the walk as an element of a
        // `[default]` list or a value of a `[String: default]` map, which the two guards above route to a
        // `defaultsRules` node. A rule that reaches this arm by another shape would otherwise fail the export of the
        // whole document.
        is EffectiveDefaultsEntry -> ruleNode(value, name = null)
        // A container contribution in a rule's body has no node of its own. It is written as its projection, the shape
        // of `docs/specs/composable-defaults-spec.md` §8, as the dump writes it.
        is EffectiveContainerContribution -> valueNode(value.project())
    }

    /**
     * The node of a map key, a primitive (`docs/specs/map-key-types.md`), as a typed primitive node and not as its
     * `.xdl` literal.
     */
    private fun keyNode(key: EffectiveValue): Json = primitiveNode(key as EffectivePrimitive)

    private fun primitiveNode(value: EffectivePrimitive): Json {
        val (kind, v) = when (val p = value.value) {
            is PrimitiveValue.Bool -> "Bool" to jbool(p.v)
            is PrimitiveValue.Int -> "Int" to Json.Num(p.v)
            // A whole `Float` in the range of `Long` is written as an integer, `2` and not `2.0` (`Json.Real`). A
            // reader takes the kind from `primitiveKind`, and not from the literal.
            is PrimitiveValue.Float -> "Float" to Json.Real(p.v)
            is PrimitiveValue.Str -> "String" to jstr(p.v)
            is PrimitiveValue.Sym -> "Symbol" to jstr(p.v)
        }
        return jobj("kind" to jstr("primitive"), "primitiveKind" to jstr(kind), "value" to v)
    }

    private fun composedListNode(list: EffectiveComposedList): Json = jobj(
        "kind" to jstr("composedList"),
        "elements" to jarr(list.elements.map { el ->
            jobj(
                "op" to jstr(el.provenance.op.name),
                "origin" to originNode(el.provenance.origin),
                "value" to valueNode(el.value),
            )
        }),
        "removed" to jarr(list.removed.map { r ->
            jobj(
                "value" to jstr(CompositionRendering.compactValue(r.value)),
                "removedBy" to originNode(r.removedBy),
                "addedBy" to originNode(r.addedBy),
            )
        }),
        "unmatchedRemoves" to list.unmatchedRemoves.takeIf { it.isNotEmpty() }?.let { removes ->
            jarr(removes.map { u -> jobj("value" to jstr(CompositionRendering.compactValue(u.value)), "removedBy" to originNode(u.removedBy)) })
        },
        "window" to windowNode(list.windowClip),
    )

    private fun composedMapNode(map: EffectiveComposedMap): Json = jobj(
        "kind" to jstr("composedMap"),
        "entries" to jarr(map.entries.map { entry ->
            when (entry) {
                is CleanMapEntry -> jobj(
                    "key" to keyNode(entry.key),
                    "op" to entry.provenance?.let { jstr(it.op.name) },
                    "origin" to entry.provenance?.let { originNode(it.origin) },
                    "overrides" to entry.overrides.takeIf { it.isNotEmpty() }?.let { jarr(it.map(::originNode)) },
                    "agrees" to entry.agrees.takeIf { it.isNotEmpty() }?.let { jarr(it.map(::originNode)) },
                    "value" to valueNode(entry.value),
                )
                is PoisonedMapEntry -> jobj(
                    "key" to keyNode(entry.key),
                    "poison" to jobj(
                        "detail" to jstr(entry.detail),
                        "contributors" to poisonContributorsJson(entry.contributors),
                        "escapes" to jarr(entry.escapes.map(::jstr)),
                    ),
                )
            }
        }),
        "removed" to jarr(map.removed.map { r ->
            jobj(
                "key" to keyNode(r.key),
                "removedBy" to originNode(r.removedBy),
                "addedBy" to originNode(r.addedBy),
            )
        }),
        "unmatchedRemoves" to map.unmatchedRemoves.takeIf { it.isNotEmpty() }?.let { removes ->
            jarr(removes.map { u -> jobj("key" to keyNode(u.value), "removedBy" to originNode(u.removedBy)) })
        },
        "window" to windowNode(map.windowClip),
    )

    private fun defaultsRulesNode(list: EffectiveList): Json = jobj(
        "kind" to jstr("defaultsRules"),
        "rules" to jarr(list.elements.map { ruleNode(it as EffectiveDefaultsEntry, name = null) }),
    )

    /**
     * The `defaultsRules` node of a `[String: default]` map of presets (`docs/specs/presets-spec.md` §5), as
     * [defaultsRulesNode] writes it for a list, with the name of each preset, its key.
     *
     * Deliberate: the rules are an array with a `name` each, and not an object keyed by name, so that the two shapes of
     * rules read alike, as in the dump.
     */
    private fun defaultsRuleMapNode(map: EffectiveMap): Json = jobj(
        "kind" to jstr("defaultsRules"),
        "rules" to jarr(map.entries.map { entry ->
            ruleNode(entry.value as EffectiveDefaultsEntry, name = keyText(entry.key))
        }),
    )

    /** The name of a preset, the text of its key, or null for a key that is not a string. */
    private fun keyText(key: EffectiveValue): String? =
        ((key as? EffectivePrimitive)?.value as? PrimitiveValue.Str)?.v

    /** The node of the rule [entry], of either shape. [name] is the key of a preset, and null for a rule of a list. */
    private fun ruleNode(entry: EffectiveDefaultsEntry, name: String?): Json = jobj(
        "name" to name?.let(::jstr),
        "head" to jstr(entry.head.headText()),
        "scope" to jstr(renderScopeLabel(entry.scope)),
        "properties" to jarr(entry.properties.map(::propertyNode)),
    )

    private fun originNode(origin: CompositionOrigin): Json = when (origin) {
        CompositionOrigin.Config -> jobj("kind" to jstr("config"))
        is CompositionOrigin.Contribution -> jobj(
            "kind" to jstr("contribution"),
            "document" to jstr(origin.documentName),
            "layer" to jstr(origin.layer),
            "rank" to jint(origin.rank),
            "scope" to origin.scope?.let { jstr(renderScopeLabel(it)) },
        )
    }

    private fun windowNode(clip: WindowClip?): Json? {
        if (clip == null) return null
        return jobj(
            "floorOrigin" to clip.floorOrigin?.let(::originNode),
            "unobservedBelow" to jint(clip.unobservedBelow),
            "lockOrigin" to clip.lockOrigin?.let(::originNode),
            "unobservedAbove" to jint(clip.unobservedAbove),
        )
    }
}
