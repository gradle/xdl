package xdl.schema.ast

// The accessors of the package and the imports of a `SchemaFile`. This file holds them once for the modules that
// read a schema's package and imports.

import xdl.annotations.StableContract

@StableContract
val SchemaFile.packageParts: List<String>
    get() = pkg?.name?.parts?.map { it.name } ?: emptyList()

/** The package of each `import`, as its segments, in source order. */
@StableContract
val SchemaFile.importParts: List<List<String>>
    get() = imports.map { imp -> imp.name.parts.map { it.name } }

@StableContract
val SchemaFile.packageName: String
    get() = packageParts.joinToString(".")

val SchemaFile.packageNameOrNull: String?
    get() = pkg?.name?.parts?.joinToString(".") { it.name }
