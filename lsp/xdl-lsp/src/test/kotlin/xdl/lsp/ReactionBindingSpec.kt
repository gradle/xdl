package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.TextEdit
import xdl.conventions.JavaNames
import xdl.lsp.internal.Uris
import xdl.data.ParseResult
import xdl.data.Parser
import java.io.File

/**
 * The discovery of the plugin descriptors beside a schema, and the edit that appends a reaction to the `reactions`
 * list of a descriptor ([ReactionBinding]).
 */
class ReactionBindingSpec : FunSpec({

    val classRef = ":a.b.FooReaction"

    fun descriptor(text: String, uri: String = "file:///p.xdl"): ReactionBinding.Descriptor {
        val parsed = Parser.parse(uri, text) as ParseResult.Valid
        val plugin = parsed.file.bodies.first { it.simpleName?.name == "plugin" }
        return ReactionBinding.Descriptor(uri, "p", text, parsed.sourceMap, plugin)
    }

    fun applied(text: String, edit: TextEdit): String {
        val sm = (Parser.parse("file:///p.xdl", text) as ParseResult.Valid).sourceMap
        val start = sm.offsetOf(edit.range.start.line + 1, edit.range.start.character + 1)
        val end = sm.offsetOf(edit.range.end.line + 1, edit.range.end.character + 1)
        return text.substring(0, start) + edit.newText + text.substring(end)
    }

    test("classRefFor builds the :pkg.TypeReaction symbol") {
        ReactionBinding.classRefFor(listOf("a", "b"), "Foo") shouldBe ":a.b.FooReaction"
        ReactionBinding.classRefFor(emptyList(), "Foo") shouldBe ":FooReaction"
    }

    test("classRefFor never produces a ref the ClassRef check would reject") {
        // A reference that the "Add Reaction" action writes passes the check that the server runs on each `ClassRef`
        // of a descriptor (`PluginAuthoring.classRefProblems`). The `Reaction` suffix keeps a reserved name, such
        // as `record`, out of the type segment. The package segments are the schema's `package`, which
        // `classRefFor` does not check, so the inputs have no reserved package segment.
        for (ref in listOf(
            ReactionBinding.classRefFor(listOf("a", "b"), "Foo"),
            ReactionBinding.classRefFor(emptyList(), "Foo"),
            ReactionBinding.classRefFor(listOf("com", "example"), "record"),
        )) {
            JavaNames.classRefProblem(ref.removePrefix(":")) shouldBe null
        }
    }

    test("appends to a multi-line list, matching the element indentation") {
        val text = "plugin {\n  reactions [\n    :a.b.Existing\n  ]\n}\n"
        val out = applied(text, ReactionBinding.appendEdit(descriptor(text), classRef)!!)
        out shouldBe "plugin {\n  reactions [\n    :a.b.Existing\n    :a.b.FooReaction\n  ]\n}\n"
    }

    test("appends to a single-line list with a comma") {
        val text = "plugin {\n  reactions [:a.b.Existing]\n}\n"
        val out = applied(text, ReactionBinding.appendEdit(descriptor(text), classRef)!!)
        out shouldBe "plugin {\n  reactions [:a.b.Existing, :a.b.FooReaction]\n}\n"
    }

    test("expands an empty list into a fresh multi-line one") {
        val text = "plugin {\n  reactions []\n}\n"
        val out = applied(text, ReactionBinding.appendEdit(descriptor(text), classRef)!!)
        out shouldBe "plugin {\n  reactions [\n    :a.b.FooReaction\n  ]\n}\n"
    }

    test("adds the reactions property to a non-empty plugin body") {
        val text = "plugin {\n  displayName \"Lib\"\n}\n"
        val out = applied(text, ReactionBinding.appendEdit(descriptor(text), classRef)!!)
        out shouldBe "plugin {\n  displayName \"Lib\"\n  reactions [\n    :a.b.FooReaction\n  ]\n}\n"
    }

    test("adds the reactions property to an empty plugin body") {
        val text = "plugin {\n}\n"
        val out = applied(text, ReactionBinding.appendEdit(descriptor(text), classRef)!!)
        out shouldBe "plugin {\n  reactions [\n    :a.b.FooReaction\n  ]\n}\n"
    }

    test("is idempotent — no edit when the reaction is already listed") {
        val text = "plugin {\n  reactions [\n    :a.b.FooReaction\n  ]\n}\n"
        ReactionBinding.appendEdit(descriptor(text), classRef).shouldBeNull()
    }

    test("bails when reactions is present but not a list") {
        val text = "plugin {\n  reactions :oops\n}\n"
        ReactionBinding.appendEdit(descriptor(text), classRef).shouldBeNull()
    }

    test("a descriptor headed by the bootstrap's qualified block name is a plugin descriptor") {
        // The qualified block name reaches the bootstrap root where another root shares the block name `plugin`
        // (`docs/specs/root-block-names.md` §2.1).
        val text = "xdl.gradle.bootstrap.plugin {\n  reactions [:a.b.Existing]\n}\n"
        val found = ReactionBinding.parse("file:///com.example.lib.xdl", text).shouldNotBeNull()
        applied(text, ReactionBinding.appendEdit(found, classRef)!!) shouldBe
            "xdl.gradle.bootstrap.plugin {\n  reactions [:a.b.Existing, :a.b.FooReaction]\n}\n"

        val dir = tempdir()
        File(dir, "com.example.lib.xdl").writeText(text)
        ReactionBinding.discover(dir.toPath()) { null }.map { it.pluginId } shouldBe listOf("com.example.lib")
    }

    test("another package's `plugin` block name heads no plugin descriptor") {
        ReactionBinding.parse("file:///p.xdl", "b.plugin {\n}\n").shouldBeNull()
    }

    test("the ClassRef check reads a descriptor headed by the qualified block name") {
        val text = "xdl.gradle.bootstrap.plugin {\n  implementationClass :my-plugin.Foo\n}\n"
        val file = (Parser.parse("file:///p.xdl", text) as ParseResult.Valid).file

        PluginAuthoring.classRefProblems("file:///p.xdl", file).map { it.loc } shouldBe listOf(text.indexOf(":my-plugin.Foo"))
    }

    test("discovers plugin descriptors in a source dir, excluding non-plugin and build scripts") {
        val dir = tempdir()
        File(dir, "com.example.lib.xdl").writeText("plugin {\n  displayName \"Lib\"\n}\n")
        File(dir, "other.xdl").writeText("settings {\n}\n") // a top-level body other than `plugin`
        File(dir, "settings.gradle.xdl").writeText("plugin {\n}\n") // a build script, excluded by its name
        val found = ReactionBinding.discover(dir.toPath()) { null }
        found shouldHaveSize 1
        found.single().pluginId shouldBe "com.example.lib"
    }

    test("discovery prefers an open buffer's content over disk") {
        val dir = tempdir()
        val file = File(dir, "p.xdl").apply { writeText("settings {\n}\n") } // not a descriptor on disk
        val uri = Uris.toUri(file.toPath())
        val found = ReactionBinding.discover(dir.toPath()) { if (it == uri) ReactionBinding.OpenBuffer(uri, "plugin {\n}\n", 1) else null }
        found.map { it.pluginId } shouldBe listOf("p")
    }
})
