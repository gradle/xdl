package xdl.lsp

import xdl.eval.QName
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion

/**
 * The record whose body an anonymous block of a configuration is, found from the declared type of its position. That
 * type can hold the record in a list, a map value or a union, as a value of `[String: LibraryNotation]?` does, where
 * `type LibraryNotation = String | Library`.
 *
 * It descends through the containers and the unions to the records that declare the property of the cursor. When none
 * or several do, it gives null, so that navigation never reaches a wrong target.
 */
internal object AnonymousRecordResolver {

    fun findContainerRecord(type: ResolvedType, propName: String): ResolvedRecord? =
        collect(type, propName, mutableSetOf()).distinctBy { it.qname }.singleOrNull()

    private fun collect(
        type: ResolvedType,
        propName: String,
        seen: MutableSet<QName>,
    ): List<ResolvedRecord> = when (type) {
        is ResolvedRecord -> {
            if (!seen.add(type.qname)) emptyList()
            else if (type.properties.any { it.name == propName }) listOf(type)
            else emptyList()
        }
        is ResolvedList -> collect(type.element, propName, seen)
        // A map key is a primitive or a refinement (`docs/specs/map-key-types.md` §1), and holds no record.
        is ResolvedMap -> collect(type.value, propName, seen)
        is ResolvedUnion -> type.branches.flatMap { collect(it, propName, seen) }
        else -> emptyList()
    }
}
