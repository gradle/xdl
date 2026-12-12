package xdl.text

import xdl.annotations.StableContract

/**
 * A node with a source span from [loc] to before [endLoc]. A tool that maps a node to a range has one overload for
 * both languages, since the AST roots of both extend it.
 *
 * In a tree that a parser builds, the span of a node lies within the source and within the span of the node that holds
 * it.
 */
@StableContract
interface Located {
    val loc: Loc

    /** The exclusive end of the span, at least [loc] and at most the source length. */
    val endLoc: Loc
}
