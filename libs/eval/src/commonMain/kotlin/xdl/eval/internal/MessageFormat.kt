package xdl.eval.internal

// The phrasing that the registry and the evaluator share in diagnostics: an English list, the order of declaration
// sites, and a site as text.

import kotlin.jvm.JvmName
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedRoot
import xdl.text.SourceMap
import xdl.text.locationPrefix

internal fun oxfordList(items: List<String>, conjunction: String = "and"): String = when (items.size) {
    0 -> ""
    1 -> items[0]
    2 -> "${items[0]} $conjunction ${items[1]}"
    else -> items.dropLast(1).joinToString(", ") + ", $conjunction " + items.last()
}

/**
 * The extensions in the order of their declaration sites. A diagnostic of a collision of extension block names lists
 * them in this order, at the registry build and at an activation.
 */
internal fun List<ResolvedExtension>.sortedByDeclarationSite(): List<ResolvedExtension> =
    sortedWith(compareBy({ it.declaredIn }, { it.declaredAt }))

/**
 * The roots in the order of the sites of their block names. The diagnostics of [BlockNames] list the declarers of a
 * shared block name in this order.
 */
@JvmName("sortedRootsByDeclarationSite")
internal fun List<ResolvedRoot>.sortedByDeclarationSite(): List<ResolvedRoot> =
    sortedWith(compareBy({ it.declaredIn }, { it.declaredAt }))

/** The site of the declaration, as `document:line:column`. */
internal fun ResolvedExtension.formatLocation(sourceMaps: Map<String, SourceMap>): String =
    formatSite(declaredIn, declaredAt, sourceMaps)

/** The site of the block name, as `document:line:column`. */
internal fun ResolvedRoot.formatLocation(sourceMaps: Map<String, SourceMap>): String =
    formatSite(declaredIn, declaredAt, sourceMaps)

private fun formatSite(documentName: String, loc: Int, sourceMaps: Map<String, SourceMap>): String {
    val sm = sourceMaps[documentName] ?: error("missing source map for $documentName")
    return locationPrefix(documentName, sm.resolve(loc))
}
