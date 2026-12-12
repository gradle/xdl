package xdl.eval

import xdl.annotations.StableContract
import xdl.data.ast.NamedBlock

/**
 * The resolver of a quoted rule into the [EffectiveDefaultsEntry] that the evaluator embeds in the tree. A rule is a
 * [NamedBlock], such as `Head { … }` or `A & B { … }`, in a `[default]`-typed list or as a value of a
 * `[String: default]`-typed map. The interface keeps the resolution of rules out of this module. The evaluator takes a
 * resolver, and the default resolver of this module resolves no rule.
 *
 * [resolve] gives null when the head does not resolve. The evaluator then leaves the rule out of the tree, as it leaves
 * out any value that does not evaluate.
 *
 * Deliberate: the entry carries no diagnostics. The build of the [DefaultsEnvironment] reports the errors of each
 * rule, and the entry would report them a second time.
 *
 * [resolve] must be safe to call from several threads, since evaluations run in parallel and share a resolver. An
 * implementation takes a new [BodyEvaluator] at each call and keeps no mutable state between calls.
 */
@StableContract
fun interface DefaultsRuleResolver {
    fun resolve(registry: SchemaRegistry, rule: NamedBlock): EffectiveDefaultsEntry?
}
