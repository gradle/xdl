package xdl.lsp.support

import java.io.File

/**
 * A schema and its configurations, for the tests in this module and in others that validate through the server. The
 * tests run over pipes, by pull diagnostics, or with the programs over a socket. They share the text, so that each
 * checks the same facts of the language, over its own transport.
 *
 * The schema is small. Its root carries an intersection of traits, and its extension is for that intersection. A test
 * whose configuration activates `hotReload` then checks that the properties of the traits merge and that the extension
 * applies, besides the types of values.
 */
object WebAppFixture {

    /** A valid schema, in which `HotReload` applies to `WebApp`, the root that carries both traits. */
    val schema = """
        trait JavaComponent { javaVersion: Int }
        trait HotReloadable
        root WebApp with JavaComponent & HotReloadable {
          webApp { port: Int = 8080 }
        }
        extension HotReload for JavaComponent & HotReloadable {
          hotReload { reloadDelayMs: Int = 0 }
        }
    """.trimIndent() + "\n"

    /** A configuration valid against [schema], which sets the trait property and activates the extension. */
    val goodConfig = "webApp {\n  javaVersion 17\n  hotReload {\n    reloadDelayMs 200\n  }\n}\n"

    /** Invalid against [schema], with a C-class type mismatch at `javaVersion`, an `Int`. */
    val badConfig = "webApp {\n  javaVersion \"seventeen\"\n}\n"

    /** A schema that parses, with an R-class error of the registry, since the type of `size` resolves to nothing. */
    val brokenSchema = "root Broken {\n  broken { size: Nonexistent }\n}\n"

    /** A schema that does not parse, since an optional property has a default. */
    val badSchema = "root T {\n  t { x: Int? = 3 }\n}\n"

    /** [dir], after writing [schema] to `schema.xdls` in it, the only file that a scan of a workspace requires. */
    fun writeSchema(dir: File): File = dir.also { File(it, "schema.xdls").writeText(schema) }

    /** [dir], after writing [schema], [goodConfig] and [badConfig] to `schema.xdls`, `good.xdl` and `bad.xdl` in it. */
    fun writeWorkspace(dir: File): File = writeSchema(dir).also {
        File(it, "good.xdl").writeText(goodConfig)
        File(it, "bad.xdl").writeText(badConfig)
    }
}
