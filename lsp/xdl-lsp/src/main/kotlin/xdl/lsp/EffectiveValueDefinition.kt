package xdl.lsp

import org.eclipse.lsp4j.Location
import xdl.eval.ExtensibleScope
import xdl.eval.ResolvedType

/** The goto-definition of a node of the effective tree: the location of the name of its declaration in a schema. */
internal object EffectiveValueDefinition {

    fun compute(found: FoundNode, index: SchemaIndex): Location? = when (found) {
        is FoundNode.Property -> (found.owner as? ExtensibleScope)
            ?.let { SchemaDecls.locationOfProperty(it, found.property.name, index) }
        is FoundNode.RecordName -> definitionForScope(found.record.type, index)
        is FoundNode.ExtensionName -> definitionForScope(found.extension.record.type, index)
        is FoundNode.DefaultsEntryHead ->
            index.indexedForEntryHead(found.entry, found.component)?.let { SchemaDecls.locationOfDecl(it) }
        // An anonymous block has no name (`hasWrittenName`), but it has a resolved type, such as the branch that
        // structural inference picked, as a typed head does. Its opening `{` then navigates as a `RecordName` does.
        is FoundNode.RecordOpening -> definitionForScope(found.record.type, index)
        is FoundNode.ListOpening,
        is FoundNode.MapOpening,
        is FoundNode.PrimitiveBody,
        is FoundNode.ComposedListOpening,
        is FoundNode.ComposedMapOpening,
        is FoundNode.CompositionElement,
        is FoundNode.CompositionEntry,
        is FoundNode.PoisonEntry,
        is FoundNode.PoisonValue -> null
    }

    private fun definitionForScope(type: ResolvedType, index: SchemaIndex): Location? =
        (type as? ExtensibleScope)?.let { index.findScope(it) }?.let { SchemaDecls.locationOfDecl(it) }
}
