package xdl.editor

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.editor.model.ClassRef
import xdl.editor.model.Control
import xdl.editor.model.Node
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.ResolvedProperty
import xdl.eval.SchemaRegistry

/**
 * How [EditorModelBuilder] reads [ClassRefSlots] (`docs/specs/visual-editor-model.md` §5.1). The slots of these
 * tests name a class for `main` and for `hooks`, and record each property that the builder asks them about.
 */
class ClassRefSlotsSpec : FunSpec({

    val schema = """
        type Ref = Symbol

        root Plugin {
          plugin {
            main: Ref?
            hooks: [Ref]?
            tags: [Symbol]?
            name: String?
          }
        }
    """.trimIndent()

    fun model(config: String, slots: ClassRefSlots): Node {
        val registry = (SchemaRegistry.build(listOf(NamedSchema("s.xdls", schema))) as RegistryBuildResult.Built).registry
        val parsed = Parser.parse("c.xdl", config) as ParseResult.Valid
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap)
        return EditorModelBuilder.build(registry, parsed.file, parsed.sourceMap, result, classRefs = slots).root!!
    }

    val asked = mutableListOf<String>()
    val slots = ClassRefSlots { _, p: ResolvedProperty ->
        asked += p.name
        when (p.name) {
            "main" -> ClassRef("a.Plugin", nestedAllowed = false)
            "hooks" -> ClassRef("a.Hook")
            else -> null
        }
    }

    test("the field of a class slot and of its elements carries the class reference") {
        asked.clear()
        val root = model("plugin {\n  main :x.Main\n  hooks [:x.A, :x.B]\n  tags [:t]\n}\n", slots)
        val main = root.children.single { it.name == "main" }
        (main.type.control as Control.Text).classRef shouldBe ClassRef("a.Plugin", nestedAllowed = false)
        val hooks = root.children.single { it.name == "hooks" }
        ((hooks.type.control as Control.ListOf).element as Control.Text).classRef shouldBe ClassRef("a.Hook")
        hooks.children.map { (it.type.control as Control.Text).classRef } shouldBe listOf(ClassRef("a.Hook"), ClassRef("a.Hook"))
        val tags = root.children.single { it.name == "tags" }
        ((tags.type.control as Control.ListOf).element as Control.Text).classRef shouldBe null
        asked.sorted() shouldBe listOf("hooks", "main", "tags")
    }

    test("without slots no field carries a class reference") {
        val root = model("plugin {\n  main :x.Main\n}\n", ClassRefSlots.NONE)
        (root.children.single { it.name == "main" }.type.control as Control.Text).classRef shouldBe null
        EditorModelDump.render(xdl.editor.model.EditorModel(xdl.editor.model.ModelState.CURRENT, root)).contains("class") shouldBe false
    }

    test("the dump names the slot's class and its supertype") {
        val dump = EditorModelDump.render(xdl.editor.model.EditorModel(xdl.editor.model.ModelState.CURRENT, model("plugin {\n  main :x.Main\n}\n", slots)))
        dump.lines().single { it.trim().startsWith("main:") }.trim() shouldBe "main: Symbol?  SET_HERE  = :x.Main  (config)  [class <: a.Plugin, top-level]"
    }
})
