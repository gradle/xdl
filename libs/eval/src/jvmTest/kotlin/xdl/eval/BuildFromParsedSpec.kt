package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

/**
 * The equality of [SchemaRegistry.buildFromParsed] and [SchemaRegistry.build] over the same sources. The schemas are
 * in two packages, and one imports the other. `R` then resolves only when the registry builder reads the package and
 * the imports of a parsed schema as it reads those of a source (`adoptParsed` in `RegistryBuilder`).
 */
class BuildFromParsedSpec : FunSpec({

    fun parsed(schemas: List<NamedSchema>): List<ParsedNamedSchema> =
        schemas.map { requireNotNull(ParsedNamedSchema.parse(it)) { "expected ${it.documentName} to parse" } }

    fun evalDump(registry: SchemaRegistry, config: String): String? {
        val parsed = xdl.data.Parser.parse("c.xdl", config) as xdl.data.ParseResult.Valid
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap)
        return result.definition?.let { EffectiveDefinitionDumper.dump(it) }
    }

    test("buildFromParsed is equivalent to build over the same sources") {
        val schemas = listOf(
            NamedSchema(
                "lib.xdls",
                "package app\n\nimport core\n\nroot Lib {\n  lib {\n    dep: R\n  }\n}\n",
            ),
            NamedSchema(
                "core.xdls",
                "package core\n\nrecord R {\n  name: String\n}\n",
            ),
        )

        val fromSource = SchemaRegistry.build(schemas)
        val fromParsed = SchemaRegistry.buildFromParsed(parsed(schemas))
        check(fromSource is RegistryBuildResult.Built) { "build failed: $fromSource" }
        check(fromParsed is RegistryBuildResult.Built) { "buildFromParsed failed: $fromParsed" }

        fromParsed.registry.knownBlockNames() shouldBe fromSource.registry.knownBlockNames()
        fromParsed.registry.warnings().map { it.message } shouldBe fromSource.registry.warnings().map { it.message }

        val config = "lib {\n  dep {\n    name \"x\"\n  }\n}\n"
        evalDump(fromParsed.registry, config) shouldBe evalDump(fromSource.registry, config)
    }

    test("buildFromParsed preserves R-class build errors") {
        val dupes = listOf(
            NamedSchema("x.xdls", "record Dup {\n  a: Int\n}\n"),
            NamedSchema("y.xdls", "record Dup {\n  b: Int\n}\n"),
        )
        val fromSource = SchemaRegistry.build(dupes)
        val fromParsed = SchemaRegistry.buildFromParsed(parsed(dupes))
        check(fromSource is RegistryBuildResult.Errors)
        check(fromParsed is RegistryBuildResult.Errors)
        fromParsed.errors.map { it.message } shouldBe fromSource.errors.map { it.message }
    }

    test("ParsedNamedSchema.parse yields build-ready form for a valid schema and null for a malformed one") {
        ParsedNamedSchema.parse(NamedSchema("ok.xdls", "record R {\n  name: String\n}\n")).shouldNotBeNull()
        ParsedNamedSchema.parse(NamedSchema("bad.xdls", "record R {\n  name:\n}\n")).shouldBeNull()
    }
})
