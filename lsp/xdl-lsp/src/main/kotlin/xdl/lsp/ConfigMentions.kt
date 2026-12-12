package xdl.lsp

import xdl.data.ast.AnonymousBlock
import xdl.data.ast.ConfigFile
import xdl.data.ast.IdentifierValue
import xdl.data.ast.ListValue
import xdl.data.ast.MapValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.Value

/**
 * Whether a configuration mentions an identifier in its text: in a head, as a property name or as an identifier map
 * key. A rename skips a document with no effective tree, and names such a document to the user only when it mentions
 * the name. The test resolves no types, which is enough to relate a document that does not evaluate.
 *
 * Any component of a compound head, `A & B`, is a mention, and not only the first. A qualified component, such as
 * `a.Dep`, mentions only its last segment, which spells the declaration.
 *
 * Deliberate: a qualified component matches on its last segment, and not on its qualifier or its dotted form. A
 * package qualifier names a package, and a match on it would report every document that mentions any name of that
 * package. A match on the dotted form would report none of them.
 */
internal object ConfigMentions {

    fun mentions(file: ConfigFile, name: String): Boolean = file.bodies.any { inValue(it, name) }

    private fun anyProp(props: List<PropertyAssignment>, name: String): Boolean =
        props.any { it.name.name == name || inValue(it.value, name) }

    private fun inValue(value: Value, name: String): Boolean = when (value) {
        is NamedBlock -> value.head.any { h -> h.last.name == name } || anyProp(value.properties, name)
        is AnonymousBlock -> anyProp(value.properties, name)
        is ListValue -> value.elements.any { inValue(it, name) }
        is MapValue -> value.entries.any { inValue(it.key, name) || inValue(it.value, name) }
        is IdentifierValue -> value.name == name
        else -> false
    }
}
