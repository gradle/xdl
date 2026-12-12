package xdl.editeval

import xdl.eval.NamedSchema

/**
 * The bootstrap schema of the Gradle integration, read from a copy in the resources of this module
 * (`docs/specs/edit-planner-eval.md` §4). It is a copy of `BootstrapSchemas` in `xdl-runtime`, and its resource is a
 * copy of the resource of `BootstrapSchemas`,
 * `platforms/dsl/xdl-runtime/src/main/resources/xdl-bootstrap/settings-bootstrap.xdls`.
 *
 * Deliberate: a copy, not a dependency on `xdl-runtime`; see §4.
 *
 * TODO: Compare the copy with its original. Today nothing compares them, and a change to the original fails no check.
 *
 * TODO: Read the bootstrap schema from the Gradle distribution of the wrapper of this repository, when that
 * distribution carries XDL, and delete the copy.
 */
object BootstrapSchemaCopy {

    private const val DOCUMENT_NAME = "settings-bootstrap.xdls"

    /** The bootstrap schemas, as `BootstrapSchemas.all()` returns them, under the same document name. */
    fun all(): List<NamedSchema> = listOf(NamedSchema(DOCUMENT_NAME, read(DOCUMENT_NAME)))

    private fun read(resource: String): String {
        val stream = BootstrapSchemaCopy::class.java.getResourceAsStream(resource)
            ?: error("bootstrap schema resource not found on the classpath: $resource")
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
