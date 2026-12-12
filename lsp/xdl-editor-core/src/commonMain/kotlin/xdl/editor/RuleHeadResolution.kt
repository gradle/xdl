package xdl.editor

import xdl.data.ast.IdentifierValue
import xdl.data.ast.MapValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.StringValue
import xdl.data.ast.Value
import xdl.defaults.PresetLayer
import xdl.defaults.PresetTable
import xdl.editor.model.HeadChoice
import xdl.editor.model.HeadKind
import xdl.editor.model.RuleTarget
import xdl.eval.ExtensibleScope
import xdl.eval.QName
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedProperty
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedTrait
import xdl.eval.SchemaRegistry
import xdl.eval.declaredProperties
import xdl.eval.isQuotationOnly
import xdl.lsp.RuleHeads
import xdl.lsp.RuleHeads.RuleHeadMatch
import xdl.lsp.SchemaDecls
import xdl.lsp.SchemaIndex

/**
 * What a rule head names (`docs/specs/visual-editor-model.md` §8): the head choices that a quotation slot offers, and
 * the resolution of a written or requested head.
 *
 * Both read [RuleHeads], which resolves a head as the composition of defaults does, so that the choices hold only
 * heads that resolve. A preset head that names nothing in the schema can name a live preset (see
 * `PresetItems.liveTarget`) of the table (`docs/specs/presets-spec.md` §17.3).
 */
internal object RuleHeadResolution {

    /** A resolved head: its [target], and the body of a rule with this head, of [scope] or else of the [traits]. */
    class Resolved(val target: RuleTarget, val scope: ExtensibleScope?, val traits: List<ResolvedTrait>) {
        /** The properties that a rule body with this head may assign, in declaration order. */
        val properties: List<ResolvedProperty>
            get() = scope?.declaredProperties
                ?: traits.flatMap { it.properties }.associateBy { it.name }.values.toList()
    }

    /** The resolution of a head: [Ok] with what it resolves to, or [Problem] with why it names no single scope. */
    sealed interface Outcome {
        class Ok(val resolved: Resolved) : Outcome
        class Problem(val message: String) : Outcome
    }

    /**
     * The head of each preset written in the [written] map of a `[String: default]` slot, by preset key, for the
     * cycle check of [resolve]. It leaves out a head with more than one component.
     */
    fun sameDocumentHeads(written: MapValue?): Map<String, String> = written?.entries.orEmpty().mapNotNull { e ->
        val key = presetKeyOf(e.key) ?: return@mapNotNull null
        val head = (e.value as? NamedBlock)?.head?.singleOrNull()?.text ?: return@mapNotNull null
        key to head
    }.toMap()

    /** The name of the preset that is written as the [key] of a `[String: default]` entry. */
    fun presetKeyOf(key: Value): String? = when (key) {
        is IdentifierValue -> key.name
        is StringValue -> key.value
        else -> null
    }

    /**
     * The resolution of the head [components] of a rule in a `[default]` slot, or of a preset ([preset]) named
     * [ownKey]. Each component is as written, dotted when it is qualified.
     *
     * It refuses a preset head that names another preset when the chain of refinements through [heads], this
     * document's preset heads, comes back to [ownKey]. The composition poisons every member of such a cycle
     * (`docs/specs/presets-spec.md` §14).
     */
    fun resolve(registry: SchemaRegistry, components: List<String>, preset: Boolean, ownKey: String?, presets: PresetTable, heads: Map<String, String> = emptyMap()): Outcome {
        val head = components.joinToString(" & ")
        if (components.size > 1) {
            if (preset) return Outcome.Problem("'$head' is a trait intersection; a preset head names a root, an extension or a record")
            val seen = mutableListOf<ResolvedTrait>()
            for (c in components) {
                val trait = RuleHeads.ruleHeadCompoundComponentMatch(c, registry)?.t
                    ?: return Outcome.Problem("'$c' in '$head' names no single trait")
                if (seen.any { it === trait }) return Outcome.Problem("'$head' repeats '$c'; '&' is idempotent, so each trait may appear once")
                seen += trait
            }
            return Outcome.Ok(Resolved(RuleTarget(HeadKind.TRAITS, seen.joinToString(" & ") { it.qname.toString() }), scope = null, seen))
        }
        val name = components.single()
        val matches = RuleHeads.ruleHeadMatchesFor(name, registry)
        val usable = if (preset) matches.filter { it !is RuleHeadMatch.Trt } else matches.toList()
        when {
            usable.size == 1 -> return Outcome.Ok(resolvedOf(usable.single()))
            usable.size > 1 -> return Outcome.Problem(
                "ambiguous head '$name': it names ${usable.map { it.qname.toString() }.sorted().joinToString(", ")}",
            )
            matches.isNotEmpty() -> return Outcome.Problem("'$name' is a trait; a preset head names a root, an extension or a record")
        }
        if (preset && '.' !in name) {
            if (name == ownKey) return Outcome.Problem("'$name' cannot be its own head")
            val layer = (presets[name] as? PresetLayer)?.takeIf { it.shadowedBy == null }
            if (layer != null) {
                if (ownKey != null) {
                    cycleBack(name, ownKey, heads)?.let { return Outcome.Problem("'$name' would form a cycle: ${it.joinToString(" → ")}") }
                }
                val base = resolvedOf(scopeMatch(layer.scope))
                return Outcome.Ok(Resolved(base.target.copy(via = name), base.scope, base.traits))
            }
        }
        return Outcome.Problem("unknown target '$name' in a defaults rule")
    }

    /**
     * The cycle, from [ownKey] back to [ownKey], that the head [name] would close for the preset [ownKey]. Null when
     * the chain of refinements from [name] through [heads] ends, or loops without [ownKey].
     */
    private fun cycleBack(name: String, ownKey: String, heads: Map<String, String>): List<String>? {
        val chain = mutableListOf(name)
        var cur = name
        while (true) {
            val next = heads[cur] ?: return null
            if (next == ownKey) return listOf(ownKey) + chain + ownKey
            if (next in chain) return null
            chain += next
            cur = next
        }
    }

    private fun scopeMatch(scope: ExtensibleScope): RuleHeadMatch = when (scope) {
        is ResolvedRoot -> RuleHeadMatch.Root(scope)
        is ResolvedExtension -> RuleHeadMatch.Ext(scope)
        is ResolvedRecord -> RuleHeadMatch.Rec(scope)
    }

    private fun resolvedOf(m: RuleHeadMatch): Resolved = when (m) {
        is RuleHeadMatch.Root -> Resolved(RuleTarget(HeadKind.ROOT, m.qname.toString()), m.t, traits = emptyList())
        is RuleHeadMatch.Ext -> Resolved(RuleTarget(HeadKind.EXTENSION, m.qname.toString()), m.e, traits = emptyList())
        is RuleHeadMatch.Rec -> Resolved(RuleTarget(HeadKind.RECORD, m.qname.toString()), m.r, traits = emptyList())
        is RuleHeadMatch.Trt -> Resolved(RuleTarget(HeadKind.TRAIT, m.qname.toString()), scope = null, listOf(m.t))
    }

    /**
     * The head choices of a quotation slot, a `[String: default]` slot when [preset], in the order of
     * `docs/specs/visual-editor-model.md` §8.1.
     */
    fun choices(registry: SchemaRegistry, preset: Boolean, presets: PresetTable, index: SchemaIndex?): List<HeadChoice> {
        fun docs(qname: QName) = SplitDocs.of(index?.let { SchemaDecls.docsForQName(it, qname) }.orEmpty())
        fun choice(kind: HeadKind, qname: QName, spellings: List<String>, names: (RuleHeadMatch) -> Boolean): HeadChoice? {
            val spelling = spellings.firstOrNull { s -> RuleHeads.ruleHeadMatchesFor(s, registry).singleOrNull()?.let(names) == true } ?: return null
            val d = docs(qname)
            return HeadChoice(kind, spelling, qname.toString(), d.displayName, d.summary)
        }
        fun qualified(q: QName) = if (q.parts.size > 1) listOf(q.toString()) else emptyList()
        val out = mutableListOf<HeadChoice>()
        registry.allRoots().mapNotNullTo(out) { r ->
            choice(HeadKind.ROOT, r.qname, listOf(r.blockName, r.qname.last) + qualified(r.qname)) { it is RuleHeadMatch.Root && it.t === r }
        }
        registry.allExtensions().mapNotNullTo(out) { e ->
            choice(HeadKind.EXTENSION, e.qname, listOf(e.blockName, e.qname.last) + qualified(e.qname)) { it is RuleHeadMatch.Ext && it.e === e }
        }
        registry.allRecords().mapNotNullTo(out) { r ->
            choice(HeadKind.RECORD, r.qname, listOf(r.qname.last) + qualified(r.qname)) { it is RuleHeadMatch.Rec && it.r === r }
        }
        if (!preset) {
            registry.allTraits().filter { !it.isQuotationOnly() }.mapNotNullTo(out) { t ->
                choice(HeadKind.TRAIT, t.qname, listOf(t.qname.last) + qualified(t.qname)) { it is RuleHeadMatch.Trt && it.t === t }
            }
        } else if (!presets.isEmpty) {
            presets.entries().values.filterIsInstance<PresetLayer>().filter { it.shadowedBy == null }.forEach { layer ->
                val d = SplitDocs.ofText(layer.doc)
                out += HeadChoice(HeadKind.PRESET, layer.name, layer.scope.qname.toString(), d.displayName, d.summary)
            }
        }
        return out
    }
}
