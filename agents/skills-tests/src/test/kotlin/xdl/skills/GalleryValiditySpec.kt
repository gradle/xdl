package xdl.skills

import io.kotest.assertions.fail
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.eval.EvalErrorFormatter
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.eval.XdlsDocResolver
import xdl.text.ParseError
import xdl.text.SourceMap
import xdl.text.locationPrefix
import java.io.File
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.schema.ParseResult as SchemaParseResult
import xdl.schema.Parser as SchemaParser

/**
 * The validity of the XDL files under `agents/skills/`:
 *
 * - every `.xdls` and `.xdl` file of [Galleries.all] parses;
 * - the schemas of the language gallery build a registry with no error and resolve their doc references;
 * - the configurations of the language gallery that have a schema in it evaluate with no error;
 * - each file of the language gallery that has a copy under the tree-sitter examples equals it.
 */
class GalleryValiditySpec : FunSpec({

    context("enumeration guard") {
        test("every XDL file under agents/skills/ is covered by an enumerated gallery root") {
            val enumerated = Galleries.all.flatMap { Galleries.files(it, "xdls") + Galleries.files(it, "xdl") }.toSet()
            val escaped = (Galleries.allSkillFiles() - enumerated).map(Galleries::label)
            withClue(
                "these .xdls/.xdl files are outside every enumerated gallery root, so nothing validates " +
                    "them — add their directory to Galleries.galleryDirs (or move them under one): $escaped",
            ) {
                escaped shouldBe emptyList()
            }
        }
    }

    context("parse tier") {
        context("every gallery schema parses") {
            Galleries.all.flatMap { Galleries.files(it, "xdls") }.forEach { file ->
                test(Galleries.label(file)) {
                    when (val r = SchemaParser.parse(file.name, file.readText())) {
                        is SchemaParseResult.Valid -> {}
                        is SchemaParseResult.Invalid -> fail(r.errors.render(file.name, r.sourceMap))
                    }
                }
            }
        }

        context("every gallery config parses") {
            Galleries.all.flatMap { Galleries.files(it, "xdl") }.forEach { file ->
                test(Galleries.label(file)) {
                    when (val r = DataParser.parse(file.name, file.readText())) {
                        is DataParseResult.Valid -> {}
                        is DataParseResult.Invalid -> fail(r.errors.render(file.name, r.sourceMap))
                    }
                }
            }
        }
    }

    context("evaluate tier") {
        context("each self-contained language schema builds a clean registry") {
            Galleries.files(Galleries.language, "xdls").forEach { file ->
                test(file.name) {
                    buildRegistryOrFail(listOf(NamedSchema(file.name, file.readText())))
                }
            }
        }

        context("documented config+schema pairs evaluate without errors") {
            // The configurations of the language gallery that have a schema in it. The others are only parsed.
            listOf(
                "web-app.xdl" to "traits-extensions.xdls",
                "version-catalog.xdl" to "version-catalog.xdls",
            ).forEach { (configName, schemaName) ->
                test("$configName against $schemaName") {
                    val schema = Galleries.language.resolve(schemaName)
                    val config = Galleries.language.resolve(configName)
                    val registry = buildRegistryOrFail(listOf(NamedSchema(schema.name, schema.readText())))
                    val parsed = DataParser.parse(config.name, config.readText())
                    require(parsed is DataParseResult.Valid) { "$configName failed to parse" }
                    val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap)
                    // The clue names the file, since an error of the configuration carries `CONFIG_DOCUMENT_NAME`,
                    // in `EvaluatorImpl.kt` of `:xdl-eval`, as its document name.
                    withClue("$configName:\n" + EvalErrorFormatter.format(result.errors, parsed.sourceMap)) {
                        result.errors shouldBe emptyList()
                    }
                }
            }
        }
    }

    context("doc-reference tier") {
        context("every language gallery schema's doc references resolve") {
            // The gallery teaches the doc references of `docs/specs/xdls-doc-references.md` §2. The test fails on
            // a reference that resolves to nothing, which `XdlsDocResolver` reports only as a warning.
            Galleries.files(Galleries.language, "xdls").forEach { file ->
                test(file.name) {
                    assertDocReferencesResolve(
                        buildRegistryOrFail(listOf(NamedSchema(file.name, file.readText()))),
                        file,
                    )
                }
            }
        }
    }

    context("secondary drift guard") {
        context("language gallery matches its tree-sitter examples source (where one exists)") {
            (Galleries.files(Galleries.language, "xdls").map { it to Galleries.xdlsExamples } +
                Galleries.files(Galleries.language, "xdl").map { it to Galleries.xdlExamples })
                .forEach { (galleryFile, sourceDir) ->
                    val source = sourceDir.resolve(galleryFile.name)
                    // A file that only the gallery holds has no copy to compare.
                    if (source.isFile) {
                        test("${galleryFile.name} == tree-sitter examples copy") {
                            galleryFile.readText() shouldBe source.readText()
                        }
                    }
                }
        }
    }
})

private fun buildRegistryOrFail(schemas: List<NamedSchema>): SchemaRegistry =
    when (val r = SchemaRegistry.build(schemas)) {
        is RegistryBuildResult.Built -> r.registry
        is RegistryBuildResult.Errors ->
            fail("registry build failed:\n" + EvalErrorFormatter.formatSchemaErrors(r.errors, r.schemaSourceMaps))
    }

private fun assertDocReferencesResolve(registry: SchemaRegistry, file: File) {
    val source = file.readText()
    val parsed = SchemaParser.parse(file.name, source)
    require(parsed is SchemaParseResult.Valid) { "${file.name} failed to parse" }
    val warnings = XdlsDocResolver(registry).warningsFor(file.name, parsed.file, parsed.sourceMap)
        .map { "${locationPrefix(file.name, parsed.sourceMap.resolve(it.loc))}:${it.message}" }
    withClue("unresolved doc references in ${Galleries.label(file)}") { warnings shouldBe emptyList() }
}

/**
 * The parse errors on one line, each located by `locationPrefix`, which writes the prefix of `EvalErrorFormatter`'s
 * lines too. `:xdl-eval` has no formatter of parse errors.
 */
private fun List<ParseError>.render(name: String, sm: SourceMap): String =
    joinToString("; ") { e -> "${locationPrefix(name, sm.resolve(e.loc))}: ${e.message}" }
