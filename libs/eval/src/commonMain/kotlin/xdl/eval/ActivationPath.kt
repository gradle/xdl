package xdl.eval

/**
 * One step of an [ActivationPath]: the name of a property or of an extension activation, and the scope of the body it
 * leads into. The steps are those of `docs/specs/composable-defaults-spec.md` §7.2: a record property (`dep:Dep`), a
 * union-typed property with its branch (`u:R`), and an extension activation (`e1:E1`). A container element is not a
 * step, since it has no name. It starts a new path at its type.
 *
 * The name keeps `dep1 { … }` and `dep2 { … }` of one root apart, though their bodies have one type. The scope keeps
 * the branches of a union apart. The scope half of [equals] and of the hash reads only the identity of the scope
 * ([ResolvedRoot.equals]).
 */
class Step(val name: String, val scope: ExtensibleScope) {
    private val hash: Int = name.hashCode() * 31 + scope.hashCode()

    override fun equals(other: Any?): Boolean =
        this === other || (other is Step && other.hash == hash && other.name == name && other.scope == scope)

    override fun hashCode(): Int = hash

    /** The step as `name:Scope`, such as `dep:Dep`. Its form is stable. */
    override fun toString(): String = "$name:${scope.qname.last}"
}

/**
 * The position of a defaults cell: the [head] of its rule, and the [steps] from the head down to the cell's body
 * (`docs/specs/composable-defaults-spec.md` §7.2). [head] is a scope of the rule's fan-out, and [steps] run from the
 * outermost to the innermost. A path with no steps, a type-scoped path, addresses the body of the head, where a rule
 * such as `Dep { … }` writes its cells.
 *
 * A cell applies to a body when the body, or an ancestor, is an instance of [head] and the steps from there are [steps]
 * (§7.2). The paths that reach one body are a path and its [properSuffixes]. The evaluator builds no path. It walks the
 * trie of a [DefaultsEnvironment] beside its descent instead.
 *
 * When several paths of one contributor reach one leaf, the longer path is the more specific (§7.2). Length orders them
 * below layer and authority, and never across contributors. The composition applies the order as a rank offset per
 * step of distance when it builds the cells, not when a reader reads them.
 *
 * It computes its hash at construction, since a path is immutable and is a map key.
 */
class ActivationPath private constructor(val head: ExtensibleScope, val steps: List<Step>) {
    private val hash: Int = run {
        var h = head.hashCode()
        for (s in steps) h = h * 31 + s.hashCode()
        h
    }

    /**
     * The number of steps from the head to the addressed body. It is the distance of the type-scoped path that reaches
     * the same body ([properSuffixes]).
     */
    val size: Int get() = steps.size

    /** The scope of the addressed body, which declares the properties of its cells. */
    val innermost: ExtensibleScope get() = if (steps.isEmpty()) head else steps[steps.size - 1].scope

    operator fun plus(step: Step): ActivationPath = ActivationPath(head, steps + step)

    operator fun plus(more: List<Step>): ActivationPath =
        if (more.isEmpty()) this else ActivationPath(head, steps + more)

    /**
     * The paths that reach this path's body from a nearer head, each with its distance `k`, from 1 to [size]. The
     * distance is the number of steps a path is shorter than this one. They are in order of increasing distance, the
     * order of increasing demotion, so the nearest head comes last.
     */
    fun properSuffixes(): List<Pair<Int, ActivationPath>> {
        if (steps.isEmpty()) return emptyList()
        val out = ArrayList<Pair<Int, ActivationPath>>(steps.size)
        for (k in 1..steps.size) out += k to ActivationPath(steps[k - 1].scope, steps.subList(k, steps.size))
        return out
    }

    fun parent(): ActivationPath? =
        if (steps.isEmpty()) null else ActivationPath(head, steps.subList(0, steps.size - 1))

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ActivationPath || other.hash != hash || other.head != head || other.steps.size != steps.size) return false
        for (i in steps.indices) if (steps[i] != other.steps[i]) return false
        return true
    }

    override fun hashCode(): Int = hash

    override fun toString(): String =
        if (steps.isEmpty()) head.qname.last else head.qname.last + "." + steps.joinToString(".")

    companion object {
        fun of(head: ExtensibleScope): ActivationPath = ActivationPath(head, emptyList())

        fun of(head: ExtensibleScope, steps: List<Step>): ActivationPath = ActivationPath(head, steps)
    }
}
