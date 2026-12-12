package xdl.eval.internal

import xdl.eval.DiagnosticCodes
import xdl.eval.DiagnosticData
import xdl.eval.EvalError
import xdl.eval.RegistryWarning
import xdl.eval.ResolvedRoot
import xdl.text.SourceMap

/**
 * The spellings and the diagnostics of a shared block name, a block name that several roots declare
 * (`docs/specs/root-block-names.md` §4). This object holds the spelling of a declarer at a top-level body, and the
 * words of the two diagnostics, which give the same ways out. The two diagnostics are the warning of the registry
 * build at each declarer ([DiagnosticCodes.W_ROOT_BLOCK_NAME_SHARED]), and the error of the evaluator at a top-level
 * head written as the block name.
 *
 * A top-level body reaches a declarer by its qualified block name, `p.blockName`, when its package `p` is not empty and
 * declares the block name once. A declarer in no package, or beside another declarer in its package, has no qualified
 * spelling. At a top-level body, only a rename reaches it.
 */
internal object BlockNames {

    /**
     * The qualified block name of [root] among [declarers], the roots that declare its block name, or null when it has
     * none.
     */
    fun spellingOf(root: ResolvedRoot, declarers: List<ResolvedRoot>): String? {
        val parts = root.qname.parts
        if (parts.size == 1) return null
        val pkg = parts.subList(0, parts.size - 1)
        val samePackage = declarers.count { it.qname.parts.size == parts.size && it.qname.parts.subList(0, pkg.size) == pkg }
        return if (samePackage == 1) (pkg + root.blockName).joinToString(".") else null
    }

    /**
     * The error at a top-level head [written], from [loc] to [endLoc], that matches each of [candidates]. They are
     * every declarer of a bare block name, or the declarers in one package that a qualified head matches. [spelling] is
     * [spellingOf] over every declarer of the block name. The error names each candidate and its site, and says how to
     * reach it.
     *
     * It carries [DiagnosticCodes.C_AMBIGUOUS_TARGET], and the qualified block names as its
     * [DiagnosticData.Suggestions], each a name that replaces the head. It has no code when no candidate has a
     * qualified block name.
     */
    fun ambiguousHead(
        written: String,
        loc: Int,
        endLoc: Int,
        candidates: List<ResolvedRoot>,
        spelling: (ResolvedRoot) -> String?,
        sourceMaps: Map<String, SourceMap>,
    ): EvalError {
        val ways = WaysOut.of(candidates, spelling)
        val tail = when {
            ways.unspellable.isEmpty() -> "qualify it as ${quotedOr(ways.spellings)}"
            // TODO: Ask for a rename of every candidate but one (`docs/specs/root-block-names.md` §4.4). Today the
            // advice asks for one rename, after which a group of three or more still shares the block name.
            ways.soleGroup -> "they cannot be qualified apart, so one of them must be renamed"
            ways.spellings.isEmpty() -> renameClauses(ways.unspellable)
            else -> "qualify it as ${quotedOr(ways.spellings)}; ${renameClauses(ways.unspellable)}"
        }
        return EvalError(
            loc = loc,
            endLoc = endLoc,
            documentName = CONFIG_DOCUMENT_NAME,
            message = "ambiguous block name '$written': ${declarerList(ways.sorted, sourceMaps)} " +
                "${quantifier(ways.sorted)} declare this block name; $tail",
            code = if (ways.spellings.isNotEmpty()) DiagnosticCodes.C_AMBIGUOUS_TARGET else null,
            data = if (ways.spellings.isNotEmpty()) DiagnosticData.Suggestions(ways.spellings) else null,
        )
    }

    /**
     * The warnings of the registry build for [blockName], one for each of [declarers], at its block name. Each holds
     * the same sentence, which names the declarers and how a top-level body reaches each.
     *
     * The advice names a top-level body, the only position that names a root only by its block name
     * (`docs/specs/root-block-names.md` §4.1 and §6.1). The rename clauses ([renameClauses]) name no position, and
     * the endings of the advice are those of §4.3.
     */
    fun sharedBlockNameWarnings(
        blockName: String,
        declarers: List<ResolvedRoot>,
        sourceMaps: Map<String, SourceMap>,
    ): List<RegistryWarning> {
        val ways = WaysOut.of(declarers) { spellingOf(it, declarers) }
        val tail = when {
            ways.unspellable.isEmpty() -> "a top-level body must write it qualified, as ${quotedOr(ways.spellings)}"
            // TODO: Ask for a rename of every declarer but one (`docs/specs/root-block-names.md` §4.4). Today the
            // advice asks for one rename, after which a group of three or more still shares the block name.
            ways.soleGroup ->
                "they cannot be qualified apart, so one of them must be renamed before a top-level body can use it"
            ways.spellings.isEmpty() -> "a top-level body can reach none of them; ${renameClauses(ways.unspellable)}"
            else -> "a top-level body must write it qualified, as ${quotedOr(ways.spellings)}; " +
                renameClauses(ways.unspellable)
        }
        val message = "roots ${declarerList(ways.sorted, sourceMaps)} ${quantifier(ways.sorted)} " +
            "declare block name '$blockName'; $tail"
        return declarers.map { t ->
            RegistryWarning(
                loc = t.declaredAt,
                documentName = t.declaredIn,
                message = message,
                endLoc = t.declaredAt + t.blockName.length,
                code = DiagnosticCodes.W_ROOT_BLOCK_NAME_SHARED,
            )
        }
    }

    /** The declarers of a block name, which [WaysOut.of] splits by what reaches them at a top-level body. */
    private class WaysOut(
        /** The declarers, in the order of their sites. */
        val sorted: List<ResolvedRoot>,
        /** The qualified block names that reach some of the declarers, sorted. */
        val spellings: List<String>,
        /** The declarers that only a rename reaches. */
        val unspellable: List<ResolvedRoot>,
    ) {
        /** Whether the advice says only that the author cannot qualify the declarers apart, and asks for a rename. */
        val soleGroup: Boolean
            get() = spellings.isEmpty() && unspellable.all { packageOf(it) == packageOf(unspellable[0]) }

        companion object {
            fun of(candidates: List<ResolvedRoot>, spelling: (ResolvedRoot) -> String?): WaysOut {
                val sorted = candidates.sortedByDeclarationSite()
                val spelled = sorted.map { it to spelling(it) }
                return WaysOut(
                    sorted,
                    spelled.mapNotNull { it.second }.sorted(),
                    spelled.filter { it.second == null }.map { it.first },
                )
            }
        }
    }

    private fun declarerList(sorted: List<ResolvedRoot>, sourceMaps: Map<String, SourceMap>): String =
        oxfordList(sorted.map { "'${it.qname}' (at ${it.formatLocation(sourceMaps)})" })

    private fun quantifier(sorted: List<ResolvedRoot>): String = if (sorted.size == 2) "both" else "all"

    private fun quotedOr(spellings: List<String>): String = oxfordList(spellings.map { "'$it'" }, conjunction = "or")

    /**
     * The rename advice for [unspellable], one clause for each package, in the order of the sites
     * (`docs/specs/root-block-names.md` §4.3). A group in one package has two members at least, since a lone declarer
     * in its package is spellable. The declarers in no package are never the sole group here ([WaysOut.soleGroup]).
     */
    private fun renameClauses(unspellable: List<ResolvedRoot>): String =
        unspellable.groupBy(::packageOf).entries.joinToString("; ") { (pkg, group) ->
            val names = oxfordList(group.map { "'${it.qname}'" })
            when {
                // TODO: Ask for a rename of every member but one (`docs/specs/root-block-names.md` §4.4). Today the
                // clause asks for one rename, after which a group of three or more still shares the block name.
                pkg.isNotEmpty() -> "$names cannot be qualified apart, so reaching them requires renaming one"
                group.size == 1 -> "$names is in no package and cannot be qualified, so reaching it requires renaming it"
                else -> "$names are in no package and cannot be qualified, so reaching each requires renaming it"
            }
        }

    private fun packageOf(root: ResolvedRoot): List<String> = root.qname.parts.dropLast(1)
}
