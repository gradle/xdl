package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentItem
import xdl.data.ParseResult
import xdl.lsp.support.uriOf
import java.io.File

/**
 * The definition of a reaction `ClassRef` in a plugin descriptor, the source file of the reaction class in the layout
 * that [ReactionClassRefDefinition] reads.
 */
class ReactionClassRefDefinitionSpec : FunSpec({

    fun parseFile(uri: String, text: String) =
        (xdl.data.Parser.parse(uri, text) as ParseResult.Valid).file

    val descriptorText = "plugin {\n  reactions [\n    :my.JavaLibraryReaction\n  ]\n}\n"

    fun workspace(ws: File, withJava: Boolean): String {
        val descriptor = File(ws, "build-logic/src/main/xdl/com.example.lib.xdl")
            .apply { parentFile.mkdirs(); writeText(descriptorText) }
        if (withJava) {
            File(ws, "build-logic/src/main/java/my").mkdirs()
            File(ws, "build-logic/src/main/java/my/JavaLibraryReaction.java").writeText(
                "package my;\n\nimport org.gradle.api.xdl.Reaction;\n\npublic class JavaLibraryReaction implements Reaction {\n}\n",
            )
        }
        return uriOf(descriptor)
    }

    test("navigates a reaction ClassRef to its sibling src/main/java source, on the class declaration") {
        val ws = tempdir().realpathed()
        val uri = workspace(ws, withJava = true)
        val file = parseFile(uri, descriptorText)

        val loc = ReactionClassRefDefinition.compute(file, descriptorText.indexOf("JavaLibraryReaction"), uri)!!
        loc.uri shouldBe uriOf(File(ws, "build-logic/src/main/java/my/JavaLibraryReaction.java"))
        loc.range.start.line shouldBe 4 // the line of `public class JavaLibraryReaction`, from 0
    }

    test("returns null when the reaction source file does not exist") {
        val ws = tempdir().realpathed()
        val uri = workspace(ws, withJava = false)
        val file = parseFile(uri, descriptorText)
        ReactionClassRefDefinition.compute(file, descriptorText.indexOf("JavaLibraryReaction"), uri) shouldBe null
    }

    test("returns null when the cursor is not on a reaction ClassRef") {
        val ws = tempdir().realpathed()
        val uri = workspace(ws, withJava = true)
        val file = parseFile(uri, descriptorText)
        ReactionClassRefDefinition.compute(file, descriptorText.indexOf("plugin"), uri) shouldBe null
    }

    test("navigates a reaction ClassRef in a descriptor headed by the bootstrap's qualified block name") {
        // The qualified block name reaches the bootstrap root where another root shares the block name `plugin`
        // (`docs/specs/root-block-names.md` §2.1).
        val ws = tempdir().realpathed()
        val uri = workspace(ws, withJava = true)
        val text = "xdl.gradle.bootstrap.plugin {\n  reactions [\n    :my.JavaLibraryReaction\n  ]\n}\n"
        val file = parseFile(uri, text)

        val loc = ReactionClassRefDefinition.compute(file, text.indexOf("JavaLibraryReaction"), uri)!!
        loc.uri shouldBe uriOf(File(ws, "build-logic/src/main/java/my/JavaLibraryReaction.java"))
    }

    test("returns null for a config that is not a plugin descriptor") {
        val ws = tempdir().realpathed()
        val text = "settings {\n  reactions [\n    :my.JavaLibraryReaction\n  ]\n}\n"
        val f = File(ws, "x/settings.gradle.xdl").apply { parentFile.mkdirs(); writeText(text) }
        ReactionClassRefDefinition.compute(parseFile(uriOf(f), text), text.indexOf("JavaLibraryReaction"), uriOf(f)) shouldBe null
    }

    test("Coordinator.computeDefinition resolves a reaction ClassRef in an open descriptor") {
        val ws = tempdir().realpathed()
        val uri = workspace(ws, withJava = true)
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val coordinator = Coordinator(DocumentStore(), pool, contexts, DiagnosticsPublisher { null })
        coordinator.onDidOpen(TextDocumentItem(uri, "xdl", 1, descriptorText))
        check(coordinator.awaitIdle()) { "coordinator did not converge" }

        val loc = coordinator.computeDefinition(uri, Position(2, 8))!! // on `:my.JavaLibraryReaction`
        loc.uri shouldBe uriOf(File(ws, "build-logic/src/main/java/my/JavaLibraryReaction.java"))
        coordinator.shutdown()
    }
})
