package xdl.conventions

import xdl.annotations.StableContract

/**
 * The labels of a union's list branch and map branch, XDL's empty-list and empty-map literals. The label
 * vocabulary is the contract of `ConfigurationNode.resolvedBranch()` in `xdl-api`.
 *
 * A layer that writes the label as a `case` label from the schema spells it with these constants. So does a layer
 * that returns it from the resolved type. If two spellings differed, a `case` label that one layer writes would match
 * no label that the other returns. `docs/specs/conventions-charter.md` §3.3 names the layers.
 *
 * Deliberate: a container's label has no element type, for the reason in `docs/specs/union-branches.md` §4.
 * Why two such layers share a module is `docs/specs/conventions-charter.md` §1.
 *
 * Deliberate: `DocReferenceScanner.LIST_SHAPE` and `MAP_SHAPE` in `:xdl-text` spell the same two strings, for
 * the doc reference syntax `[U.[]]`. The two pairs stay separate; see `docs/specs/conventions-charter.md` §3.3.
 */
@StableContract
object UnionBranchLabels {

    const val LIST = "[]"

    const val MAP = "[:]"
}
