package xdl.defaults

// The vocabulary of a composition of defaults (`docs/specs/composable-defaults-spec.md` §2): its layers, its
// contributors, their authority order and the contributions of rules. The caller of the composition names the layers
// and the contributors, and builds the orders. No layer has a meaning here. The file also holds the helpers that more
// than one part of the composition calls.

import xdl.annotations.StableContract
import xdl.data.ast.NamedBlock

/**
 * A layer of the composition (`docs/specs/composable-defaults-spec.md` §2). The composition reads a layer only as its
 * place in a [Layers] order, and writes [label] in the provenance of a default, such as `settings default for …`.
 */
@StableContract
data class LayerId(val label: String)

/**
 * A contributor of the composition, the component that ships a set of defaults
 * (`docs/specs/composable-defaults-spec.md` §2). It is a node of the [AuthorityOrder]. The composition orders
 * contributors canonically by [id], and writes [id] as the label of a contributor in a poison. It does not parse [id].
 */
@StableContract
data class ContributorId(val id: String)

/**
 * The total order of the layers of a composition, the first axis of its fold order
 * (`docs/specs/composable-defaults-spec.md` §2).
 */
@StableContract
class Layers private constructor(private val rankByLabel: Map<String, Int>) {
    /** The precedence of [s], higher for a higher layer, or null when [s] is not a layer of this order. */
    fun precedenceOrNull(s: LayerId): Int? = rankByLabel[s.label]

    /**
     * The precedence of [s], higher for a higher layer.
     *
     * @throws IllegalStateException when [s] is not a layer of this order.
     */
    fun precedence(s: LayerId): Int =
        precedenceOrNull(s) ?: error("layer '${s.label}' is not part of this Layers order")

    companion object {
        fun of(lowestToHighest: List<LayerId>): Layers =
            Layers(lowestToHighest.withIndex().associate { (i, s) -> s.label to i })

        /** An order of one layer, for a composition with one source of defaults. */
        fun single(s: LayerId): Layers = of(listOf(s))
    }
}

/**
 * The nodes that each node of [nodes] reaches by one or more [edges]. A node reaches itself only through a cycle,
 * which has no meaning here; each caller gives it one. An edge to a node outside [nodes] is not followed.
 */
internal fun <N> transitiveClosure(nodes: Set<N>, edges: Map<N, Set<N>>): Map<N, Set<N>> =
    nodes.associateWith { start ->
        val acc = LinkedHashSet<N>()
        val stack = ArrayDeque(edges[start].orEmpty().filter { it in nodes })
        while (stack.isNotEmpty()) {
            val d = stack.removeLast()
            if (acc.add(d)) stack.addAll(edges[d].orEmpty().filter { it in nodes })
        }
        acc
    }

/**
 * Whether a contribution point is written or inherited, and how it is inherited (`docs/specs/presets-spec.md` §17.2),
 * the third axis of the fold order, after layer and authority. That spec calls it the plane of the point, which is not
 * a plane of the list fold (`docs/specs/composable-defaults-spec.md` §5.1). A point written in a rule body is
 * [Written]. A point that a reference to a preset brings from that preset's layer is [Referenced], and a point that a
 * refining head brings from its base is [Refined]. Only the expansion of a reference or of a refinement makes an
 * inherited point. Where layer and authority leave two points unordered, [above] orders them within one contributor,
 * and [writtenAbove] between contributors.
 */
internal enum class Plane {
    Written,

    /** A point of a preset that the body references (`docs/specs/presets-spec.md` §14 and §17.5). */
    Referenced,

    /**
     * A point of the base that a refining head inherits (`docs/specs/presets-spec.md` §17.3). It is below the points
     * that the body of the refinement references, so that the refinement overrides its base with what its body names.
     */
    Refined;

    /** Whether this plane is above [other] within one contributor, in the order of the constants. */
    fun above(other: Plane): Boolean = ordinal < other.ordinal

    /**
     * Whether this plane is above [other] between contributors. Only a written plane is above an inherited one, and
     * [Referenced] and [Refined] are unordered. The order of the two is a fact of one contributor's preset
     * (`docs/specs/presets-spec.md` §17.2).
     */
    fun writtenAbove(other: Plane): Boolean = this == Written && other != Written
}

/** The relation of one contributor to another in an [AuthorityOrder]. */
@StableContract
enum class Authority { ABOVE, BELOW, INCOMPARABLE }

/**
 * The authority order of the contributors of one layer, the second axis of the fold order
 * (`docs/specs/composable-defaults-spec.md` §2). The caller supplies it, a partial order, whose [compare] gives for
 * `b` and `a` the converse of what it gives for `a` and `b`. [reachability] builds one from a dependency graph.
 */
@StableContract
fun interface AuthorityOrder {
    /**
     * The relation of [a] to [b], [Authority.ABOVE] when the defaults of [a] override those of [b].
     */
    fun compare(a: ContributorId, b: ContributorId): Authority

    companion object {
        /** The order in which every two contributors are incomparable, for a layer with one contributor. */
        val NONE = AuthorityOrder { _, _ -> Authority.INCOMPARABLE }

        /**
         * The order in which `a` is above `b` when `b` is reachable from `a` in [dependsOn]
         * (`docs/specs/composable-defaults-spec.md` §2). An edge from `a` to `b` there means that `a` depends on `b`.
         * It computes the closure once, with [transitiveClosure].
         *
         * Deliberate: two contributors that reach each other through a cycle are incomparable, and not each above the
         * other. The order is then antisymmetric, where reachability is not, and the maximal antichain of a cell does
         * not drop them both. Dependency metadata can hold a cycle, such as gradle/gradle#22850. [findCycle] gives a
         * cycle to report.
         */
        fun reachability(dependsOn: Map<ContributorId, Set<ContributorId>>): AuthorityOrder {
            // The nodes are every contributor that the graph names. A dependency with no edge of its own is not a key
            // of `dependsOn`, and `transitiveClosure` follows no edge to a node outside its set.
            val allIds = dependsOn.keys + dependsOn.values.flatten()
            val closure = transitiveClosure(allIds, dependsOn)
            return AuthorityOrder { a, b ->
                val aReachesB = closure[a]?.contains(b) == true
                val bReachesA = closure[b]?.contains(a) == true
                when {
                    aReachesB && bReachesA -> Authority.INCOMPARABLE // they reach each other through a cycle
                    aReachesB -> Authority.ABOVE
                    bReachesA -> Authority.BELOW
                    else -> Authority.INCOMPARABLE
                }
            }
        }

        /**
         * A cycle of [dependsOn] as the path of its nodes, its first node again at the end, or null when there is none.
         * A caller reports it, so that an author can break the cycle.
         */
        fun findCycle(dependsOn: Map<ContributorId, Set<ContributorId>>): List<ContributorId>? {
            val onStack = LinkedHashSet<ContributorId>() // the path of the walk, in order
            val done = HashSet<ContributorId>()
            fun dfs(n: ContributorId): List<ContributorId>? {
                onStack.add(n)
                for (d in dependsOn[n].orEmpty()) {
                    if (d in onStack) return onStack.dropWhile { it != d } + d // the edge closes a cycle
                    if (d !in done) dfs(d)?.let { return it }
                }
                onStack.remove(n)
                done.add(n)
                return null
            }
            for (n in dependsOn.keys) {
                if (n !in done) dfs(n)?.let { return it }
            }
            return null
        }
    }
}

/**
 * The items of the highest layer of [items] whose contributor no other contributor of that layer is above, by
 * [authority] (`docs/specs/composable-defaults-spec.md` §2). [refineGroup] narrows the items of each contributor
 * before the authority test, such as to the most specific rules of the contributor. The result holds the items of each
 * contributor together, the contributors in the order of their first items in [items], so its first item is a stable
 * pick.
 *
 * @throws NoSuchElementException when [items] is empty.
 * @throws IllegalStateException when the layer of an item is not a layer of [layers].
 */
internal inline fun <T> maximalAntichain(
    items: List<T>,
    layerOf: (T) -> LayerId,
    contributorOf: (T) -> ContributorId,
    layers: Layers,
    authority: AuthorityOrder,
    refineGroup: (List<T>) -> List<T> = { it },
): List<T> {
    val topPrec = items.maxOf { layers.precedence(layerOf(it)) }
    val top = items.filter { layers.precedence(layerOf(it)) == topPrec }
    val perContributor = LinkedHashMap<ContributorId, List<T>>()
    for ((contributor, cs) in top.groupBy(contributorOf)) {
        perContributor[contributor] = refineGroup(cs)
    }
    val kept = perContributor.keys.filter { c ->
        perContributor.keys.none { d -> d != c && authority.compare(d, c) == Authority.ABOVE }
    }
    return kept.flatMap { perContributor.getValue(it) }
}

/**
 * A named rule, the value of one entry of a `[String: default]` slot of presets (`docs/specs/presets-spec.md` §4).
 * Its head resolves as the head of a preset ([DefaultsEntryResolver.resolvePresetHead]).
 */
data class NamedRule(
    /** The text of the entry's key, the name that invokes the preset. */
    val name: String,
    /**
     * The start of the entry's key, in the rule's document. Navigation to the definition of the preset goes there,
     * and not to the rule's body (`docs/specs/presets-spec.md` §7).
     */
    val keyLoc: Int,
    /** The exclusive end of the entry's key. */
    val keyEndLoc: Int,
    val rule: NamedBlock,
    /**
     * The text of the entry's `///` doc comment (`docs/specs/xdl-doc-comments.md` §3), as
     * [xdl.data.ast.DocComment.text] holds it, or null when the entry has none.
     */
    val doc: String?,
)

/**
 * The rules of one document of defaults, with the [layer] and the [contributor] they compose at. Either list of rules
 * may be empty. The [rules] compose into the cells of the environment, and the [presetRules] into the table of
 * presets, apart from them (`docs/specs/presets-spec.md` §5).
 */
@StableContract
class Contribution(
    val layer: LayerId,
    val contributor: ContributorId,
    val documentName: String,
    /** The rules of the document's `[default]` slot, which the engine resolves with one [xdl.eval.BodyEvaluator]. */
    val rules: List<NamedBlock>,
    /** The named rules of the document's `[String: default]` slot. */
    val presetRules: List<NamedRule> = emptyList(),
)

/**
 * The cause that the detail of a poison gives for a conflict between two contributors that no authority edge orders.
 * A poison of a scalar cell, of a container cell and of the head of a preset gives it alike.
 */
internal const val INCOMPARABLE_DETAIL = "incomparable — neither depends on the other"

/**
 * The cause that the detail of a poison gives for a conflict between two rules of one contributor at one specificity
 * rank (`docs/specs/composable-defaults-spec.md` §2).
 */
internal const val SAME_SPECIFICITY_DETAIL = "defined at the same specificity"
