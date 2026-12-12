package xdl.eval

import xdl.annotations.StableContract

/**
 * The result of [SchemaRegistry.build] and [SchemaRegistry.buildFromParsed]. Both forms carry the source maps of the
 * schemas that the build reads, by document name. A source map turns the offset of a diagnostic into a line and a
 * column.
 */
@StableContract
sealed interface RegistryBuildResult {
    val schemaSourceMaps: Map<String, xdl.text.SourceMap>

    @StableContract
    data class Built(
        val registry: SchemaRegistry,
    ) : RegistryBuildResult {
        override val schemaSourceMaps: Map<String, xdl.text.SourceMap>
            get() = registry.schemaSourceMaps()
    }

    @StableContract
    data class Errors(
        /** One error, the first (`docs/specs/schema-registry.md` §3). */
        val errors: List<EvalError>,
        override val schemaSourceMaps: Map<String, xdl.text.SourceMap>,
    ) : RegistryBuildResult
}
