package xdl.lsp

import xdl.eval.QName
import xdl.eval.isQuotationOnly
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedProperty
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedTrait
import xdl.eval.SchemaRegistry

/**
 * The lookups of the head of a defaults rule over the public surface of [SchemaRegistry]. Completion reads them, and
 * so do the modules that depend on this one where they read a head. They resolve a head by
 * `docs/specs/defaults-as-typed-data.md` §3.1, as `DefaultsEntryResolver` in `:xdl-defaults` does, which is internal
 * there. They are public so that every module that reads a rule head resolves it as `:xdl-defaults` does.
 */
object RuleHeads {

    /**
     * A scope that a rule head names: a root, an extension, a trait or a record. It holds the declaration, whose
     * equality is identity, so that the two spellings of one scope are one match in a set. It mirrors
     * `DefaultsEntryResolver.Match` in `:xdl-defaults`.
     */
    sealed interface RuleHeadMatch {
        /**
         * The qname of the declaration, which is written in a qualified head. `DefaultsEntryResolver.Match` has no such
         * member.
         */
        val qname: QName

        data class Root(val t: ResolvedRoot) : RuleHeadMatch { override val qname get() = t.qname }
        data class Ext(val e: ResolvedExtension) : RuleHeadMatch { override val qname get() = e.qname }
        data class Trt(val t: ResolvedTrait) : RuleHeadMatch { override val qname get() = t.qname }
        data class Rec(val r: ResolvedRecord) : RuleHeadMatch { override val qname get() = r.qname }
    }

    /**
     * Every scope that the solo head [name] names: as [absoluteMatch] when [name] is qualified, else as
     * `DefaultsEntryResolver.matchesFor` in `:xdl-defaults` reads a bare head. A block name that several roots share
     * gives each of them (`docs/specs/root-block-names.md` §6.1). The set leaves out the quotation-only traits, by the
     * filter of [SchemaRegistry.ruleHeadTraitsWithSimpleName].
     */
    fun ruleHeadMatchesFor(name: String, registry: SchemaRegistry): Set<RuleHeadMatch> {
        absoluteQNameOf(name)?.let { return absoluteMatch(it, registry) }
        val out = LinkedHashSet<RuleHeadMatch>()
        registry.rootsWithBlockName(name).forEach { out += RuleHeadMatch.Root(it) }
        registry.rootsWithSimpleName(name).forEach { out += RuleHeadMatch.Root(it) }
        registry.findExtensionsByBlockName(name).forEach { out += RuleHeadMatch.Ext(it) }
        registry.extensionsWithSimpleName(name).forEach { out += RuleHeadMatch.Ext(it) }
        registry.ruleHeadTraitsWithSimpleName(name).forEach { out += RuleHeadMatch.Trt(it) }
        registry.recordsWithSimpleName(name).forEach { out += RuleHeadMatch.Rec(it) }
        return out
    }

    /**
     * The trait that [name] names as a component of a compound head, `A & B`, by its qname when [name] is qualified. It
     * is null when [name] names no single trait, or names a record. It resolves [name] as `resolveCompoundHead` in
     * `:xdl-defaults` resolves a component, the quotation-only traits included.
     */
    fun ruleHeadCompoundComponentMatch(name: String, registry: SchemaRegistry): RuleHeadMatch.Trt? {
        absoluteQNameOf(name)?.let { qname -> return registry.resolveTrait(qname)?.let { RuleHeadMatch.Trt(it) } }
        val traits = registry.traitsWithSimpleName(name)
        val records = registry.recordsWithSimpleName(name)
        return if (traits.size == 1 && records.isEmpty()) RuleHeadMatch.Trt(traits[0]) else null
    }

    /**
     * The qname that [name] spells when it is qualified, or null when it is a bare name. It splits a written head as
     * `QualifiedName.isQualified` in `:xdl-data` does. A caller reads a top-level head with
     * [SchemaRegistry.rootAtTopLevel] instead (`docs/specs/root-block-names.md` §2.1).
     */
    fun absoluteQNameOf(name: String): QName? = if ('.' in name) QName(name.split('.')) else null

    /**
     * The scope that the qualified solo head [qname] names, or the empty set. It reads the declarations as
     * `DefaultsEntryResolver.absoluteMatch` in `:xdl-defaults` does, and gives the empty set for a quotation-only trait
     * ([isQuotationOnly]), which `resolveAbsoluteHead` there refuses.
     */
    fun absoluteMatch(qname: QName, registry: SchemaRegistry): Set<RuleHeadMatch> {
        registry.resolveRootByQName(qname)?.let { return setOf(RuleHeadMatch.Root(it)) }
        registry.resolveExtensionByQName(qname)?.let { return setOf(RuleHeadMatch.Ext(it)) }
        registry.resolveRecord(qname)?.let { return setOf(RuleHeadMatch.Rec(it)) }
        registry.resolveTrait(qname)?.takeIf { !it.isQuotationOnly() }?.let { return setOf(RuleHeadMatch.Trt(it)) }
        return emptySet()
    }

    /** The scope that the written component [name] of a rule head names. */
    fun resolveRuleHeadIdent(name: String, compound: Boolean, registry: SchemaRegistry): RuleHeadMatch? =
        if (compound) ruleHeadCompoundComponentMatch(name, registry)
        else ruleHeadMatchesFor(name, registry).singleOrNull()

    /**
     * The traits of the compound head [names], in written order. It is null when a component names no single trait
     * ([ruleHeadCompoundComponentMatch]), or repeats the trait of an earlier component, by identity, as `Dup & a.Dup`
     * does.
     *
     * Deliberate: a repeated component gives null and is not dropped, since `:xdl-defaults` refuses it
     * (`docs/specs/defaults-as-typed-data.md` §3.1).
     */
    fun ruleHeadCompoundTraits(names: List<String>, registry: SchemaRegistry): List<ResolvedTrait>? {
        val traits = ArrayList<ResolvedTrait>(names.size)
        for (name in names) {
            val trait = ruleHeadCompoundComponentMatch(name, registry)?.t ?: return null
            if (traits.any { it === trait }) return null
            traits += trait
        }
        return traits
    }

    /**
     * The properties that the body of the compound rule [names] may assign, those of each trait of
     * [ruleHeadCompoundTraits]. A name that two traits declare takes the later trait's property, as
     * `resolveCompoundHead` and `walkBody` in `:xdl-defaults` merge them. It is null where [ruleHeadCompoundTraits] is.
     */
    fun ruleHeadCompoundBodyProperties(names: List<String>, registry: SchemaRegistry): List<ResolvedProperty>? =
        ruleHeadCompoundTraits(names, registry)?.flatMap { it.properties }?.associateBy { it.name }?.values?.toList()

    /**
     * The traits that completion offers at a component of a compound head, as in `defaults [ A & | ]`. They are the
     * names of [SchemaRegistry.knownTraitNames] that [ruleHeadCompoundComponentMatch] resolves, the quotation-only
     * traits included. A name that several packages declare, or that a trait and a record share, gives none.
     *
     * The list leaves out each trait that a [written] component names, by identity, so that a bare `A` leaves out
     * `a.A`. A repeated component is an error ([ruleHeadCompoundTraits]). The did-you-mean of `:xdl-defaults` leaves
     * such a trait out too (`DefaultsEntryResolver.namedBesides`). A written component that names no single trait
     * leaves out nothing.
     */
    fun ruleHeadCompoundCandidates(registry: SchemaRegistry, written: List<String>): List<RuleHeadMatch.Trt> =
        registry.knownTraitNames()
            .mapNotNull { ruleHeadCompoundComponentMatch(it, registry) }
            .notNamedBy(written, registry)

    /**
     * Every scope that a qualified solo rule head can name, one match for each declaration, for the completion of a
     * dotted head (`docs/specs/defaults-as-typed-data.md` §3.1). A declaration is a candidate when [absoluteMatch]
     * resolves its qname. A quotation-only trait is then not a candidate, and neither is a block name, since a
     * qualified rule head names a declared qname.
     */
    fun qualifiedRuleHeadCandidates(registry: SchemaRegistry): List<RuleHeadMatch> =
        (registry.allRoots().map { it.qname } + registry.allExtensions().map { it.qname } +
            registry.allRecords().map { it.qname } + registry.allTraits().map { it.qname })
            .filter { it.hasPackage }
            .mapNotNull { absoluteMatch(it, registry).singleOrNull() }

    /**
     * The traits that a qualified component of a compound head can name, as in `A & b.|`. They are the traits in a
     * package that [ruleHeadCompoundComponentMatch] resolves by their qname, the quotation-only ones included. The list
     * leaves out each trait that a [written] component names, as [ruleHeadCompoundCandidates] does.
     */
    fun qualifiedCompoundCandidates(registry: SchemaRegistry, written: List<String>): List<RuleHeadMatch.Trt> =
        registry.allTraits()
            .filter { it.qname.hasPackage }
            .mapNotNull { ruleHeadCompoundComponentMatch(it.qname.toString(), registry) }
            .notNamedBy(written, registry)

    /** Whether the qname has a package. A declaration in no package has no qualified spelling. */
    private val QName.hasPackage: Boolean get() = parts.size > 1

    /** These candidates without each trait that one of the [written] components names, by identity. */
    private fun List<RuleHeadMatch.Trt>.notNamedBy(written: List<String>, registry: SchemaRegistry): List<RuleHeadMatch.Trt> {
        if (written.isEmpty()) return this
        val named = written.mapNotNull { ruleHeadCompoundComponentMatch(it, registry)?.t }
        return filter { candidate -> named.none { it === candidate.t } }
    }
}
