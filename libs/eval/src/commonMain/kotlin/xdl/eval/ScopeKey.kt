package xdl.eval

import xdl.annotations.StableContract
import kotlin.jvm.JvmInline

/**
 * The scope that a defaults rule targets, the resolved head of the rule. The cells of a [DefaultsEnvironment] and an
 * embedded [EffectiveDefaultsEntry] carry it as their provenance. Its cases are [Root], [Extension], [Trait] and
 * [Record].
 *
 * The key of a root or an extension is its block name, as the registry indexes it. The key of a trait or a record is
 * its qname.
 *
 * TODO: Give two roots that share a block name different keys (`docs/specs/root-block-names.md` §6.2), and the same
 * for two extensions. Today their keys are equal. Find-references from the rule head of one root then also returns the
 * head and the instances of the other.
 */
@StableContract
sealed interface ScopeKey {
    data class Root(val blockName: String) : ScopeKey
    data class Extension(val blockName: String) : ScopeKey

    /**
     * A trait or a trait intersection that a rule targets, such as `Component { … }` or `Component & Testable { … }`.
     * The rule reaches every scope that carries the traits. Two keys are equal when they name the same set of traits,
     * since `&` is commutative. For example, `A & B` and `B & A` are one key. [members] keeps the order in which they
     * are written in this head, which its label reads ([renderScopeLabel]) and a component of the head indexes. Two
     * equal keys may list their members in different orders.
     */
    class Trait(val members: TraitMembers) : ScopeKey {
        override fun equals(other: Any?): Boolean =
            this === other || other is Trait && members.namesSameTraitsAs(other.members)

        // It does not depend on the order of the members, as `equals` does not.
        override fun hashCode(): Int = members.qnames.sumOf { it.hashCode() }

        override fun toString(): String = "Trait(members=${members.qnames})"
    }

    /**
     * A record that a rule targets, such as `Library` in `defaults [ Library { … } ]`. The rule reaches every value of
     * the record, wherever it nests.
     */
    data class Record(val qname: QName) : ScopeKey
}

/**
 * The traits of a trait-headed rule, one for each component of its head, in the order in which they are written in
 * the head. A trait appears once, which [TraitMembers.of] checks. A repeat there is an internal error, since a repeated
 * component of a head is an error before any key exists (`docs/specs/defaults-as-typed-data.md` §3.1). Two values are
 * equal when they list the same traits in the same order; [ScopeKey.Trait] compares them as sets.
 */
@JvmInline
value class TraitMembers private constructor(val qnames: List<QName>) {
    val size: Int get() = qnames.size

    operator fun get(index: Int): QName = qnames[index]

    /** Whether [other] names these traits, in any order. */
    fun namesSameTraitsAs(other: TraitMembers): Boolean =
        // Equal sizes and one inclusion make the two sets equal, since each list holds distinct traits.
        qnames.size == other.qnames.size && qnames.all { it in other.qnames }

    companion object {
        /**
         * The members [qnames], in the order of [qnames].
         *
         * @throws IllegalArgumentException when [qnames] repeats a trait.
         */
        fun of(qnames: List<QName>): TraitMembers {
            for (i in qnames.indices) {
                for (j in 0 until i) {
                    require(qnames[i] != qnames[j]) {
                        "internal error: trait '${qnames[i]}' is repeated in an intersection key; " +
                            "a repeated component is refused before a key is built"
                    }
                }
            }
            return TraitMembers(qnames.toList())
        }

        fun of(vararg qnames: QName): TraitMembers = of(qnames.asList())
    }
}
