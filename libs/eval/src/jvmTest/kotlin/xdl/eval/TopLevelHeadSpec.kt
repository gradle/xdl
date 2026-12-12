package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser

/**
 * The resolution of a top-level head by its block name, bare or qualified (`docs/specs/root-block-names.md` §2.1). For
 * an error, the tests check what the golden scenarios do not show: its code, its suggestions, its range and the absent
 * definition. The scenarios `qualified-heads.yaml` and `root-block-names.yaml` of `eval-scenarios/` assert
 * the messages.
 */
class TopLevelHeadSpec : FunSpec({

    val registry = when (
        val built = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "a.xdls",
                    """
                    package a
                    record R { av: Int? }
                    root JavaLibrary { javaLib { name: String? } }
                    root JavaApplication { javaApp { name: String? } }
                    """.trimIndent(),
                ),
                NamedSchema(
                    "d.xdls",
                    """
                    package d
                    root One { app { one: Int? } }
                    root Two { app { two: Int? } }
                    """.trimIndent(),
                ),
                NamedSchema("root.xdls", "root Root { root { r: Int? } }"),
            ),
        )
    ) {
        is RegistryBuildResult.Built -> built.registry
        is RegistryBuildResult.Errors -> error("registry build failed: ${built.errors.map { it.message }}")
    }

    fun qname(text: String) = QName(text.split("."))

    fun registryOf(vararg schemas: Pair<String, String>): SchemaRegistry =
        when (val built = SchemaRegistry.build(schemas.map { (doc, text) -> NamedSchema(doc, text) })) {
            is RegistryBuildResult.Built -> built.registry
            is RegistryBuildResult.Errors -> error("registry build failed: ${built.errors.map { it.message }}")
        }

    fun evaluate(config: String, against: SchemaRegistry = registry): EvaluationResult {
        val parsed = DataParser.parse("config", config)
        check(parsed is DataParseResult.Valid) { "config must parse: $parsed" }
        return Evaluator.evaluate(against, parsed.file, parsed.sourceMap)
    }

    val aApp = "a.xdls" to "package a\nroot App { app { fromA: Int? } }"
    val bApp = "b.xdls" to "package b\nroot App { app { fromB: Int? } }"

    test("a qualified block name reads the block names its package declares, never another package's") {
        registry.rootsAtTopLevel(listOf("a", "javaLib")).map { it.qname } shouldContainExactly
            listOf(qname("a.JavaLibrary"))
        registry.rootsAtTopLevel(listOf("javaLib")).map { it.qname } shouldContainExactly
            listOf(qname("a.JavaLibrary"))
        registry.rootsAtTopLevel(listOf("b", "javaLib")) shouldBe emptyList()
        registry.rootsAtTopLevel(listOf("a", "b", "javaLib")) shouldBe emptyList()
        // A qualified declared name, which is not a block name.
        registry.rootsAtTopLevel(listOf("a", "JavaLibrary")) shouldBe emptyList()
        registry.rootsAtTopLevel(listOf("d", "app")).map { it.qname } shouldContainExactly
            listOf(qname("d.One"), qname("d.Two"))
    }

    test("a root is spellable only in a package, and only as its package's one declarer of the block name") {
        registry.qualifiedBlockNameOf(registry.resolveRootByQName(qname("a.JavaLibrary"))!!) shouldBe "a.javaLib"
        registry.qualifiedBlockNameOf(registry.resolveRootByQName(qname("d.One"))!!) shouldBe null
        registry.qualifiedBlockNameOf(registry.resolveRootByQName(qname("Root"))!!) shouldBe null
    }

    test("a qualified block name evaluates against its root, and the definition keeps the bare block name") {
        val result = evaluate("a.javaLib {\n  name \"lib\"\n}\n")
        result.errors shouldBe emptyList()
        result.definition!!.blockName shouldBe "javaLib"
        result.definition.root.qname shouldBe qname("a.JavaLibrary")
    }

    test("a type qname at top level suggests its qualified block name, located at the whole head") {
        val error = evaluate("a.JavaLibrary {\n}\n").errors.single()
        error.message shouldBe "'a.JavaLibrary' is not a valid root; a top-level body names a " +
            "root by its block name; did you mean 'a.javaLib'?"
        (error.loc to error.endLoc) shouldBe (0 to "a.JavaLibrary".length)
        error.code shouldBe DiagnosticCodes.C_DID_YOU_MEAN
        error.data shouldBe DiagnosticData.Suggestions(listOf("a.javaLib"))
    }

    test("a misspelled qualified block name carries the package's qualified block names as suggestions") {
        val error = evaluate("a.java {\n}\n").errors.single()
        error.message shouldBe "'a.java' is not a valid root; did you mean one of 'a.javaApp', 'a.javaLib'?"
        (error.loc to error.endLoc) shouldBe (0 to "a.java".length)
        error.code shouldBe DiagnosticCodes.C_DID_YOU_MEAN
        error.data shouldBe DiagnosticData.Suggestions(listOf("a.javaApp", "a.javaLib"))
    }

    test("a qualified miss with nothing spellable to suggest carries no code") {
        for (head in listOf("d.One", "d.app", "a.R")) {
            val error = evaluate("$head {\n}\n").errors.single()
            (error.loc to error.endLoc) shouldBe (0 to head.length)
            error.code shouldBe null
            error.data shouldBe null
        }
    }

    context("a block name two or more roots declare") {
        // The rule of a shared block name is in `docs/specs/root-block-names.md` §2 and §4.

        test("a shared block name resolves to no root by itself, and every declarer stays reachable") {
            val shared = registryOf(aApp, bApp)
            shared.resolveRoot("app") shouldBe null
            shared.rootsWithBlockName("app").map { it.qname } shouldContainExactly
                listOf(qname("a.App"), qname("b.App"))
            shared.rootsAtTopLevel(listOf("a", "app")).map { it.qname } shouldContainExactly listOf(qname("a.App"))
        }

        test("a bare shared block name is an ambiguity whose Qualify-as payload is every qualified block name") {
            val result = evaluate("app {\n}\n", registryOf(aApp, bApp))
            result.definition shouldBe null
            val error = result.errors.single()
            (error.loc to error.endLoc) shouldBe (0 to "app".length)
            error.code shouldBe DiagnosticCodes.C_AMBIGUOUS_TARGET
            error.data shouldBe DiagnosticData.Suggestions(listOf("a.app", "b.app"))
        }

        test("a declarer in no package is left out of the payload, the qualifiable one kept") {
            val error = evaluate("app {\n}\n", registryOf(bApp, "root.xdls" to "root App { app { r: Int? } }"))
                .errors.single()
            error.code shouldBe DiagnosticCodes.C_AMBIGUOUS_TARGET
            error.data shouldBe DiagnosticData.Suggestions(listOf("b.app"))
        }

        test("a block name no declarer can be qualified to carries no code, bare or qualified") {
            for (head in listOf("app", "d.app")) {
                val result = evaluate("$head {\n}\n")
                result.definition shouldBe null
                val error = result.errors.single()
                error.message shouldBe "ambiguous block name '$head': 'd.One' (at d.xdls:2:12) and 'd.Two' " +
                    "(at d.xdls:3:12) both declare this block name; they cannot be qualified apart, so one of " +
                    "them must be renamed"
                (error.loc to error.endLoc) shouldBe (0 to head.length)
                error.code shouldBe null
                error.data shouldBe null
            }
        }
    }
})
