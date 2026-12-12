package xdl.eval

import xdl.annotations.StableContract
import xdl.data.ast.QualifiedName as ConfigQualifiedName
import xdl.schema.ast.LiteralValue

/**
 * A type of the schema language, resolved, each name it holds bound to its declaration. [xdl.schema.ast.TypeExpr] is
 * the type as written, which the registry build resolves into it.
 */
@StableContract
sealed interface ResolvedType

/**
 * A declaration whose body an extension can extend, by naming it in its `for` clause or by targeting a trait it
 * carries (`docs/specs/extension-targets.md` §1). Its cases are [ResolvedRoot], [ResolvedRecord] and
 * [ResolvedExtension]. The body of an extension is a scope of its own, apart from the scopes its `for` clause extends.
 * Every root, record and extension is one, and a [closed] one admits no extension.
 *
 * [traits] are the traits its `with` clause carries, possibly none. A scope with no `with` clause is extensible all the
 * same.
 */
@StableContract
sealed interface ExtensibleScope {
    val qname: QName
    val traits: Set<ResolvedTrait>

    /**
     * Whether the declaration has the `closed` modifier, which withdraws its body from extension
     * (`docs/specs/extension-targets.md` §4). It is in no [ResolvedExtension.targetScopes], and
     * [SchemaRegistry.extensionsFor] is empty for it.
     */
    val closed: Boolean
}

/** The five primitive types. They have the names and the order of [xdl.schema.ast.PrimitiveKind]. */
@StableContract
enum class PrimitiveKind { Bool, Int, Float, String, Symbol }

@StableContract
data class ResolvedPrimitive(val kind: PrimitiveKind) : ResolvedType

@StableContract
data class ResolvedList(val element: ResolvedType) : ResolvedType

/**
 * A map type, `[Key: Value]`. In a built registry, its key is a primitive or a refinement of one (`checkMapKeyType` in
 * `RegistryBuilder.kt`), or `default` in a transparent alias that no property names ([ResolvedDefaultRule]).
 */
@StableContract
data class ResolvedMap(val key: ResolvedType, val value: ResolvedType) : ResolvedType

/**
 * The built-in type `default`, a typed quotation, the type of a defaults rule (`docs/specs/defaults-as-typed-data.md`
 * §3.2). It stands in two shapes only: the list `[default]` of anonymous rules, and the map `[String: default]` of
 * named rules, the presets (`docs/specs/presets-spec.md` §2). It is never bare, nested deeper, a union branch, the
 * value of a map with another key type, or a map key. The registry build enforces this with two checks over
 * [containsDefaultRule]. One checks a union branch (`docs/specs/union-branches.md` §3.1). The other checks the type of
 * a property, for each other position. The build does not check a transparent alias that no property names, and
 * [SchemaRegistry.typeAliases] may hold `[[default]]` for it.
 *
 * Each rule is a block, `Head { … }` or `A & B { … }`. Its head resolves in the namespace of rule heads
 * (`docs/specs/defaults-as-typed-data.md` §3.1). Its body has one evaluation, at the rule, against the scope the head
 * names and not against the host. The evaluator hands every rule, anonymous or named, to the injected
 * [DefaultsRuleResolver]. `docs/specs/presets-spec.md` §4 restricts the head of a named rule to a root, an extension or
 * a record.
 *
 * The evaluator embeds each resolved rule, an [EffectiveDefaultsEntry], in the tree, like any other value. It is an
 * element of an [EffectiveList], or the value of an entry of an [EffectiveMap].
 */
data object ResolvedDefaultRule : ResolvedType

/**
 * The type name that resolves to [ResolvedDefaultRule] when it is written in a schema with one segment, before any
 * declaration of that name. A qualified name still reaches such a declaration.
 */
@StableContract
const val DEFAULT_TYPE_NAME = "default"

/**
 * A refinement type, a primitive base and a predicate that its values satisfy (`README.md`, "Refinement Types"). The
 * registry build rejects a base that is not a primitive.
 *
 * A refinement and its base, such as `Port` and `Int`, are distinct types, which keeps the type system free of
 * subtyping.
 */
@StableContract
data class ResolvedRefinement(
    /**
     * The alias that a reference reaches the type through, such as `Port` for `type Port = Int where …`, and `AP` for
     * `type AP = Port`.
     */
    val aliasName: QName,
    val base: ResolvedPrimitive,
    val predicate: ResolvedPredicate,
) : ResolvedType

/**
 * The predicate of a [ResolvedRefinement]: an [xdl.schema.ast.Predicate] that the registry build checked, with no
 * location.
 */
@StableContract
sealed interface ResolvedPredicate

/** The subject of a predicate: the value, `it`, or its length, `length`. */
@StableContract
enum class ResolvedPredicateSubject { Value, Length }

@StableContract
enum class ResolvedComparisonOp { EQ, NEQ, LT, LE, GT, GE }

internal val ResolvedComparisonOp.symbol: String
    get() = when (this) {
        ResolvedComparisonOp.EQ -> "=="
        ResolvedComparisonOp.NEQ -> "!="
        ResolvedComparisonOp.LT -> "<"
        ResolvedComparisonOp.LE -> "<="
        ResolvedComparisonOp.GT -> ">"
        ResolvedComparisonOp.GE -> ">="
    }

@StableContract
data class ResolvedComparison(
    val subject: ResolvedPredicateSubject,
    val op: ResolvedComparisonOp,
    val value: ResolvedLiteral,
) : ResolvedPredicate

/** A range test with inclusive bounds, such as `it in 1..65535` or `length in 1..64`. */
data class ResolvedRangeMembership(
    val subject: ResolvedPredicateSubject,
    val lo: ResolvedLiteral,
    val hi: ResolvedLiteral,
) : ResolvedPredicate

/** A set test, such as `it in [:on, :off]`, whose subject is the value. */
data class ResolvedSetMembership(
    val values: List<ResolvedLiteral>,
) : ResolvedPredicate

/** A regular expression test, such as `it matches r"[a-z]+"`, which must match the value from its start to its end. */
data class ResolvedMatches(val pattern: String) : ResolvedPredicate {
    /**
     * [pattern] as a [Regex], which the registry build compiles when it constructs the predicate. The build also
     * compiles the pattern earlier, to report a pattern that does not compile.
     *
     * Deliberate: it is a property of the body and not of the constructor. The generated `equals`, `hashCode` and
     * `toString` then leave it out, and two predicates with the same [pattern] are equal. Concurrent evaluations read
     * it with no coordination, since on the JVM a [Regex] is immutable and creates the state of a match at each call.
     */
    val compiled: Regex = Regex(pattern)
}

/** A literal of a predicate: its value, with no location. */
@StableContract
sealed interface ResolvedLiteral
data class ResolvedBoolLiteral(val value: Boolean) : ResolvedLiteral
@StableContract
data class ResolvedIntLiteral(val value: Long) : ResolvedLiteral
data class ResolvedFloatLiteral(val value: Double) : ResolvedLiteral
/** A string literal, its escapes decoded. */
data class ResolvedStringLiteral(val value: String) : ResolvedLiteral
/** A symbol literal; [value] is the text after the colon. */
data class ResolvedSymbolLiteral(val value: String) : ResolvedLiteral

/**
 * A record type (`README.md`, "Record Types"). The registry holds one instance for each declared record. The build
 * constructs it first and fills [properties] and [traits] later, so that records can reference each other and
 * themselves.
 *
 * Deliberate: `equals` and `hashCode` compare by identity, not by value. A registry holds one record for each qname,
 * since a second declaration of a qname is an error of the build. A comparison by value would also not end on a record
 * that references itself through [properties].
 */
@StableContract
class ResolvedRecord(
    override val qname: QName,
    override val closed: Boolean = false,
) : ResolvedType, ExtensibleScope {
    /**
     * A record with its properties and its traits, which this constructor sets in one step. The registry build uses the
     * primary constructor and fills them later. A record made outside a build has no reference to resolve first.
     */
    constructor(
        qname: QName,
        properties: List<ResolvedProperty>,
        traits: Set<ResolvedTrait>,
        closed: Boolean = false,
    ) : this(qname, closed) {
        this.properties = properties
        this.traits = traits
    }

    /** The properties of the record, which the registry build fills before it returns the registry. */
    lateinit var properties: List<ResolvedProperty>
        internal set

    /** The traits of the `with` clause, which the registry build fills as it fills [properties]. */
    override lateinit var traits: Set<ResolvedTrait>
        internal set

    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = super.hashCode()
    override fun toString(): String = "ResolvedRecord($qname)"
}

/**
 * A union type, which only a type alias declares (`README.md`, "Union Types").
 *
 * @throws IllegalArgumentException when [branchDocs] is neither empty nor as long as [branches].
 */
@StableContract
data class ResolvedUnion(
    /** The alias that a reference reaches the type through, as for a [ResolvedRefinement]. */
    val aliasName: QName,
    /** The branches, a flattened set (`docs/specs/union-branches.md` §1). */
    val branches: List<ResolvedType>,
    /**
     * The `///` runs of each branch, in the order of [branches], an empty list for a branch with none. A union built
     * with no docs leaves it empty.
     */
    val branchDocs: List<List<xdl.schema.ast.DocComment>> = emptyList(),
) : ResolvedType {
    init {
        require(branchDocs.isEmpty() || branchDocs.size == branches.size) {
            "branchDocs must be empty or have the same length as branches"
        }
    }
}

/**
 * A root (`README.md`, "Root"): its declared name, the last segment of [qname], and the [blockName] written in a
 * top-level body. Several roots may declare one block name ([SchemaRegistry.rootsWithBlockName], and
 * `docs/specs/root-block-names.md` §2.3).
 *
 * Deliberate: `equals` and `hashCode` compare by identity, as for [ResolvedRecord]. The registry keys maps by scope,
 * and a hash by value would walk [rootProperties] at each lookup of an evaluation.
 */
@StableContract
class ResolvedRoot(
    override val qname: QName,
    val blockName: String,
    val rootProperties: List<ResolvedProperty>,
    override val traits: Set<ResolvedTrait>,
    override val closed: Boolean = false,
    /**
     * The document that declares the root, the document of the site that a diagnostic of a shared block name names. It
     * is empty for a root built outside a schema.
     */
    val declaredIn: String = "",
    /**
     * The offset of the block name in [declaredIn], whose end is `declaredAt + blockName.length`; -1 for a root built
     * outside a schema.
     */
    val declaredAt: Int = -1,
) : ResolvedType, ExtensibleScope {
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = super.hashCode()
    override fun toString(): String = "ResolvedRoot($qname)"
}

/**
 * An extension (`README.md`, "Extensions"): its declared name, the last segment of [qname], and the [blockName] written
 * in a body to activate it. Its `for` clause gives [targetTraits] and [targetScopes].
 *
 * Deliberate: `equals` and `hashCode` compare by identity, as for [ResolvedRecord]. The build keys maps by extension. A
 * hash by value would walk [rootProperties], [traits] and [targetTraits] at each key operation, with an iterator for
 * each set.
 */
@StableContract
class ResolvedExtension(
    override val qname: QName,
    val blockName: String,
    val rootProperties: List<ResolvedProperty>,
    /** The traits that the `with` clause carries in the extension's own body, not the targets of its `for` clause. */
    override val traits: Set<ResolvedTrait>,
    /**
     * The traits of the `for` clause. The extension applies only to a scope that carries every one of them. The
     * declarations that the clause names go to [targetScopes].
     */
    val targetTraits: Set<ResolvedTrait>,
    /**
     * The offset of the declaration in [declaredIn], at its `closed` modifier or at its `extension` keyword. The
     * registry build locates a diagnostic of a collision there.
     */
    val declaredAt: Int,
    val declaredIn: String,
    /**
     * The offset of the declared name in [declaredIn]. Its end follows from the last segment of [qname]. It is -1 for
     * an extension built outside a schema.
     */
    val declaredNameAt: Int = -1,
    override val closed: Boolean = false,
) : ResolvedType, ExtensibleScope {
    /**
     * [targetTraits] as an array, for `isApplicable` in `RegistryBuilder.kt`.
     *
     * Deliberate: `isApplicable` iterates this array and not the set. It runs for each pair of a scope and an
     * extension, and a set allocates an iterator at each call. In a profile, those iterators were the largest
     * allocation of a registry build (measurement not recorded). Its test of membership stays `Set.contains`, which
     * allocates nothing.
     */
    internal val targetTraitArray: Array<ResolvedTrait> = targetTraits.toTypedArray()

    /**
     * The scopes that the `for` clause selects: the named bodies when it names any. When it names none, they are the
     * scopes, not closed, that carry one of [targetTraits] (`docs/specs/extension-targets.md` §2.3 and §3.2). The build
     * fills it before it returns the registry.
     */
    lateinit var targetScopes: Set<ExtensibleScope>
        internal set

    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = super.hashCode()
    override fun toString(): String = "ResolvedExtension($qname)"
}

/**
 * A trait, a contract that a `with` clause carries and that the `for` clause of an extension can target (`README.md`,
 * "Traits"). A trait is not a [ResolvedType], since no property can have a trait as its type. The build constructs it
 * first and fills [properties] later, as for a [ResolvedRecord]. It compares by identity, as a record does.
 */
class ResolvedTrait(
    val qname: QName,
    /**
     * Whether the trait has the `closed` modifier, which makes a `for` clause that names it an error
     * (`docs/specs/extension-targets.md` §4.1). The trait still merges its properties into its carriers, which it does
     * not close.
     */
    val closed: Boolean = false,
) {
    lateinit var properties: List<ResolvedProperty>
        internal set

    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = super.hashCode()
    override fun toString(): String = "ResolvedTrait($qname)"
}

/** A property of a scope or of a trait, its type resolved. */
data class ResolvedProperty(
    @StableContract
    val name: String,
    val type: ResolvedType,
    val optional: Boolean,
    /** The default written in the schema. */
    val default: LiteralValue?,
    /** The offset of the name of the property in [declaredIn]; -1 for a property built outside a schema. */
    val declaredAt: Int,
    /**
     * The document that [declaredAt] is an offset in. The property carries it, since the build merges in the properties
     * of each trait. Such a property has its declaration in the document of the trait, not of its scope. It is empty
     * for a property built outside a schema.
     */
    val declaredIn: String = "",
)

/**
 * A qualified name: the segments of its package, then the declared name. Each element of [parts] holds one segment,
 * not a joined name such as `a.b`, since two names are equal when their segments are.
 */
@StableContract
data class QName(val parts: List<String>) {
    val last: String get() = parts.last()

    /** The qname as it is written in a schema, its segments joined with `.`, such as `a.b.Foo`. Its form is stable. */
    override fun toString(): String = parts.joinToString(".")

    // Deliberate: the hash is not `List.hashCode`, which leaves the low bits of names such as `pkg.Foo1` and `pkg.Foo2`
    // close together. The bins of the symbol tables would become trees, since `HashMap` spreads a hash with only one
    // shift and one xor. In a profile, each registry build spent time in `HashMap$TreeNode.putTreeVal` on these maps
    // (measurement not recorded). The finalizer of MurmurHash3 mixes every bit into the low ones. The constructor
    // computes the hash once, since a `QName` is immutable and each lookup in a map keyed by it reads the hash.
    private val hash: Int = run {
        var h = parts.hashCode()
        h = h xor (h ushr 16)
        h *= 0x85ebca6b.toInt()
        h = h xor (h ushr 13)
        h *= 0xc2b2ae35.toInt()
        h xor (h ushr 16)
    }

    override fun hashCode(): Int = hash
}

/** The name of [type] as it is written in a schema, for messages and dumps. */
@StableContract
fun renderTypeName(type: ResolvedType): String = when (type) {
    is ResolvedPrimitive -> type.kind.name
    is ResolvedList -> "[" + renderTypeName(type.element) + "]"
    is ResolvedMap -> "[" + renderTypeName(type.key) + ": " + renderTypeName(type.value) + "]"
    is ResolvedRecord -> type.qname.last
    is ResolvedUnion -> type.aliasName.last
    is ResolvedRoot -> type.qname.last
    is ResolvedExtension -> type.qname.last
    is ResolvedRefinement -> type.aliasName.last
    ResolvedDefaultRule -> DEFAULT_TYPE_NAME
}

/**
 * The record branch of the union that the [head] of a typed record names, such as `u Dep { … }` or `u a.Dep { … }`, or
 * null. A head of one segment matches the declared name of the record, and a qualified head its qname
 * (`docs/specs/defaults-as-typed-data.md` §3.1). A head names a record by its own name, not by an alias of it
 * (`docs/specs/union-branches.md` §6, where this is open). Either form addresses one branch (§2.2).
 *
 * It is public so that each module that reads a typed record picks the same branch for a head. The evaluator builds
 * the tree with it, and the decomposition of a rule body into its leaves uses it too.
 */
fun ResolvedUnion.recordBranchNamed(head: ConfigQualifiedName): ResolvedRecord? =
    branches.firstOrNull { it is ResolvedRecord && it.answersTo(head) } as ResolvedRecord?

private fun ResolvedRecord.answersTo(head: ConfigQualifiedName): Boolean =
    if (head.isQualified) qname.parts.size == head.parts.size &&
        qname.parts.indices.all { qname.parts[it] == head.parts[it].name }
    else qname.last == head.last.name

/**
 * Whether the type is [ResolvedDefaultRule], or holds it inside a list, a map or a union. The checks of where `default`
 * may stand test it, at the registry build ([ResolvedDefaultRule]) and in a rule body
 * (`docs/specs/defaults-as-typed-data.md` §3.3).
 *
 * It reads the shape of a type, not what a record that the type names declares. The build checks the properties of
 * that record when it resolves them.
 */
@StableContract
fun ResolvedType.containsDefaultRule(): Boolean = when (this) {
    ResolvedDefaultRule -> true
    is ResolvedList -> element.containsDefaultRule()
    is ResolvedMap -> key.containsDefaultRule() || value.containsDefaultRule()
    is ResolvedUnion -> branches.any { it.containsDefaultRule() }
    is ResolvedRefinement, is ResolvedPrimitive, is ResolvedRecord, is ResolvedRoot, is ResolvedExtension -> false
}

/**
 * Whether the trait declares a property, and every property it declares is a quotation slot ([containsDefaultRule]).
 * An example is a trait whose only property is `defaults: [default]`. A quotation-only trait heads no solo defaults
 * rule, and a trait with no property is not one (`docs/specs/defaults-as-typed-data.md` §3.1).
 *
 * Deliberate: it computes its result at each call, in one pass over the properties of the trait, and the trait does not
 * store it.
 * Only the resolution and the offer of rule heads read it. A stored field would add their state to a type that every
 * reader of a registry shares.
 */
fun ResolvedTrait.isQuotationOnly(): Boolean =
    properties.isNotEmpty() && properties.all { it.type.containsDefaultRule() }

/**
 * The constraint of [p] as a label after a value, such as `in 1..65535`, `in [:on, :off]`, `== 8`,
 * `length > 0` or `matches "<pattern>"`. It leaves out the `expected` and the `it` of a message
 * ([xdl.eval.internal.RefinementChecker.describe]), since the value it follows is the subject.
 */
fun renderRefinementInlayLabel(p: ResolvedPredicate): String {
    fun lit(l: ResolvedLiteral) = renderResolvedLiteral(l)
    return when (p) {
        is ResolvedComparison -> when (p.subject) {
            ResolvedPredicateSubject.Value -> "${p.op.symbol} ${lit(p.value)}"
            ResolvedPredicateSubject.Length -> "length ${p.op.symbol} ${lit(p.value)}"
        }
        is ResolvedRangeMembership -> when (p.subject) {
            ResolvedPredicateSubject.Value -> "in ${lit(p.lo)}..${lit(p.hi)}"
            ResolvedPredicateSubject.Length -> "length in ${lit(p.lo)}..${lit(p.hi)}"
        }
        is ResolvedSetMembership -> "in [${p.values.joinToString(", ") { lit(it) }}]"
        is ResolvedMatches -> "matches \"${p.pattern}\""
    }
}

@StableContract
val ExtensibleScope.declaredProperties: List<ResolvedProperty>
    get() = when (this) {
        is ResolvedRoot -> rootProperties
        is ResolvedRecord -> properties
        is ResolvedExtension -> rootProperties
    }

/** The kind of the scope as a diagnostic writes it. */
val ExtensibleScope.kindLabel: String
    get() = when (this) {
        is ResolvedRoot -> "root"
        is ResolvedRecord -> "record"
        is ResolvedExtension -> "extension"
    }

/**
 * The kind and the declared name of the scope, such as `root JavaLibrary`. Unlike [renderScopeLabel], it names a root
 * by its declared name, not its block name. It is public so that every module that names a scope in a message or a
 * dump names it alike.
 */
val ExtensibleScope.scopeLabel: String
    get() = "$kindLabel ${qname.last}"
