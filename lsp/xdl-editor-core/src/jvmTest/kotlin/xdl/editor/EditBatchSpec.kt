package xdl.editor

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.editor.model.EditOp
import xdl.editor.model.EditPlan
import xdl.editor.model.EditorModel
import xdl.eval.EvaluationResult
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.json.Json
import xdl.lsp.ParsedSchema
import xdl.lsp.SchemaIndex

/**
 * The batch of [EditBatch]: ops planned in order over one document, and the refusals that stop a batch. The tests also
 * assert the losses, the required values and the node states that a planned batch reports.
 */
class EditBatchSpec : FunSpec({

    val schema = """
        record Res {
          cpu: Int = 1
          memory: Int = 512
        }

        record Addr {
          street: String
        }

        type Port = Int where it in 8..25

        type Place = Res | Addr | Int

        root App {
          app {
            port: Port = 8
            debug: Bool = false
            res: Res?
            place: Place?
            tags: [String]?
          }
        }
    """.trimIndent() + "\n"

    val target = RegistryTarget(schema)

    fun run(text: String, ops: String) = EditBatch.run(target, text, Json.parse(ops))

    fun planned(text: String, ops: String): EditBatch.Result.Planned =
        run(text, ops).shouldBeInstanceOf<EditBatch.Result.Planned>()

    fun refused(text: String, ops: String): String = run(text, ops).shouldBeInstanceOf<EditBatch.Result.Refused>().reason

    context("one op") {
        test("is planned and gives the node after the change") {
            val result = planned("app {\n  port 9\n}\n", """{"op": "set", "node": "port", "literal": "10"}""")
            result.single shouldBe true
            result.result shouldBe "app {\n  port 10\n}\n"
            val now = result.steps.single().now.shouldNotBeNull()
            now.id shouldBe "port"
            now.value shouldBe "10"
        }

        test("that leaves a new error is refused with no op label") {
            refused("app {\n  port 9\n}\n", """{"op": "set", "node": "port", "literal": "99"}""").startsWith("op ") shouldBe false
        }

        test("that does not decode is invalid") {
            run("app {\n}\n", """{"op": "nonsense", "node": "port"}""").shouldBeInstanceOf<EditBatch.Result.Invalid>()
                .reason shouldContain "unknown op 'nonsense'"
        }
    }

    context("an array of ops") {
        test("plans each op against the text the ops before it produce") {
            val result = planned(
                "app {\n  port 9\n}\n",
                """[{"op": "set", "node": "port", "literal": "10"}, {"op": "set", "node": "debug", "literal": "true"}]""",
            )
            result.single shouldBe false
            result.steps.size shouldBe 2
            result.result shouldContain "port 10"
            result.result shouldContain "debug true"
        }

        test("names the refused op by its number, kind and node") {
            refused(
                "app {\n  port 9\n}\n",
                """[{"op": "set", "node": "debug", "literal": "true"}, {"op": "set", "node": "port", "literal": "99"}]""",
            ) shouldStartWith "op 2 (set port): "
        }

        test("resolves a back reference to an earlier op's node") {
            val result = planned(
                "app {\n}\n",
                """[{"op": "add", "node": "res"}, {"op": "set", "node": "${'$'}1.cpu", "literal": "4"}]""",
            )
            result.result shouldContain "cpu 4"
        }

        test("is invalid when a back reference names an op that does not come before it") {
            run("app {\n}\n", """[{"op": "set", "node": "${'$'}2.cpu", "literal": "4"}]""")
                .shouldBeInstanceOf<EditBatch.Result.Invalid>().reason shouldContain "refers to op 2"
        }

        test("that is empty is invalid") {
            run("app {\n}\n", "[]").shouldBeInstanceOf<EditBatch.Result.Invalid>().reason shouldBe "no op to plan"
        }
    }

    context("an expect guard") {
        test("lets the op through when the node has the state it names") {
            planned("app {\n  port 9\n}\n", """{"op": "set", "node": "port", "literal": "10", "expect": {"value": "9"}}""")
        }

        test("refuses the op when the node has another value") {
            refused("app {\n  port 9\n}\n", """{"op": "set", "node": "port", "literal": "10", "expect": {"value": "8"}}""") shouldBe
                "node 'port' is 9 (value), expected 8"
        }
    }

    context("what a planned batch reports") {
        test("a switch that drops a written property lists it under lost, with its value") {
            val result = planned(
                "app {\n  place {\n    cpu 2\n  }\n}\n",
                """{"op": "switchBranch", "node": "place", "branch": "Int", "literal": "3"}""",
            )
            result.lost shouldContainExactly listOf("cpu 2")
        }

        test("a switch that leaves a required property empty lists it under needs") {
            val result = planned("app {\n  place 3\n}\n", """{"op": "switchBranch", "node": "place", "branch": "Addr"}""")
            result.needs.single() shouldContain "street"
        }

        test("a batch that fills the required property needs nothing") {
            val result = planned(
                "app {\n  place 3\n}\n",
                """[{"op": "switchBranch", "node": "place", "branch": "Addr"}, {"op": "set", "node": "place.street", "literal": "\"Main\""}]""",
            )
            result.needs.shouldBeEmpty()
        }

        test("the encoded answer of a write has the hashes, the changed lines and the check, and keeps the edits") {
            val before = "app {\n  port 9\n}\n"
            val result = planned(before, """{"op": "set", "node": "port", "literal": "10"}""")
            val fields = EditBatch.encode(result, before, "a", "b", write = true).toMap()
            fields["written"] shouldBe Json.Bool(true)
            fields["resultSha"] shouldBe Json.Str("b")
            fields["checked"] shouldBe Json.Str(EditBatch.CHECKED)
            (fields["edits"] as Json.Arr).items.size shouldBe 1
            ((fields["changed"] as Json.Obj).entries.toMap()["after"] as Json.Arr).items shouldContainExactly listOf(Json.Str("  port 10"))
        }

        test("the encoded answer of a dry run has no result hash, no select and no node states") {
            val before = "app {\n  port 9\n}\n"
            val result = planned(before, """{"op": "set", "node": "port", "literal": "10"}""")
            val fields = EditBatch.encode(result, before, "a", "b", write = false).toMap()
            fields["written"] shouldBe Json.Bool(false)
            fields.keys.contains("resultSha") shouldBe false
            fields.keys.contains("select") shouldBe false
            fields.keys.contains("now") shouldBe false
        }
    }
})

/** One document of [schema] as [EditBatch] reads it, evaluated with no defaults host. */
private class RegistryTarget(schema: String) : EditTarget {
    private val named = listOf(NamedSchema("schema.xdls", schema))
    private val registry: SchemaRegistry = when (val built = SchemaRegistry.build(named)) {
        is RegistryBuildResult.Built -> built.registry
        is RegistryBuildResult.Errors -> error("the schema does not build: ${built.errors}")
    }
    private val index = SchemaIndex.build(
        named.map { s ->
            val p = xdl.schema.Parser.parse(s.documentName, s.source) as xdl.schema.ParseResult.Valid
            ParsedSchema(s.documentName, p.file, p.sourceMap)
        },
    )

    private fun evaluate(file: xdl.data.ast.ConfigFile, sourceMap: xdl.text.SourceMap): EvaluationResult =
        Evaluator.evaluate(registry, file, sourceMap)

    private fun evaluation(text: String): Pair<ParseResult.Valid, EvaluationResult>? {
        val p = Parser.parse("config.xdl", text) as? ParseResult.Valid ?: return null
        return p to evaluate(p.file, p.sourceMap)
    }

    override fun model(text: String): EditorModel? {
        val (p, result) = evaluation(text) ?: return null
        return EditorModelBuilder.build(registry, p.file, p.sourceMap, result, index)
    }

    override fun plan(text: String, op: EditOp): EditPlan = EditPlanner.plan(registry, text, op, ::evaluate, index)

    override fun errors(text: String): Set<String> = when (val p = Parser.parse("config.xdl", text)) {
        is ParseResult.Invalid -> p.errors.map { it.message }.toSet()
        is ParseResult.Valid -> evaluate(p.file, p.sourceMap).errors.map { it.message }.toSet()
    }

    override fun warnings(text: String): Set<String> =
        evaluation(text)?.second?.warnings?.map { it.message }?.toSet() ?: emptySet()
}
