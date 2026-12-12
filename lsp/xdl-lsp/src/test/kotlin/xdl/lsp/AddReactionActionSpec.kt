package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.CreateFile
import org.eclipse.lsp4j.Position
import xdl.lsp.internal.Uris
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildIndex
import xdl.schema.ParseResult
import xdl.schema.Parser
import java.nio.file.Path

/**
 * The "Add Reaction" action of [AddReactionAction] on each kind of declaration, with the class it writes, the binding
 * of that class and its Java names. `AddReactionCoordinatorSpec` tests when the coordinator offers the action.
 */
class AddReactionActionSpec : FunSpec({

    val bootstrap = "package xdl.gradle.bootstrap\nroot Settings {\n  settings {\n    q: Int?\n  }\n}\n"
    val schema = """
        package a.b
        import xdl.gradle.bootstrap
        root Foo {
          foo {
            name: String
          }
        }
        record Bar {
          x: Int
        }
        trait T {
          z: Bool?
        }
        extension OnRoot for Foo {
          onRoot {
            a: Int
          }
        }
        extension OnTrait for T {
          onTrait {
            b: Int
          }
        }
        extension OnSettings for Settings {
          onSettings {
            c: Int
          }
        }
        extension OnExtension for OnRoot {
          onExtension {
            d: Int
          }
        }
        extension OnRecord for Bar {
          onRecord {
            e: Int
          }
        }
        type Baz = String
        record record {
          for: String
        }
        trait for {
          w: Bool?
        }
    """.trimIndent() + "\n"

    val parsed = Parser.parse("s.xdls", schema) as ParseResult.Valid
    val file = parsed.file
    val sourceMap = parsed.sourceMap
    val index = buildIndex(listOf(LspDoc("file:///s.xdls", schema), LspDoc("file:///bootstrap.xdls", bootstrap)))
    val sourceDir: Path = Path.of("/ws/src/main/xdl")

    fun posOf(name: String): Position =
        Positions.toLspPosition(sourceMap.resolve(file.decls.first { it.name.name == name }.name.loc))

    fun actionsFor(name: String, descriptors: List<ReactionBinding.Descriptor> = emptyList()) =
        AddReactionAction.actionsFor(file, sourceMap, posOf(name), sourceDir, createFileSupported = true, index = index, descriptors = { descriptors })

    fun descriptor(pluginId: String, text: String = "plugin {\n  displayName \"x\"\n}\n"): ReactionBinding.Descriptor =
        ReactionBinding.parse("file:///$pluginId.xdl", text)!!

    fun createdUri(action: org.eclipse.lsp4j.CodeAction): String =
        action.edit.documentChanges.mapNotNull { it.right }.filterIsInstance<CreateFile>().single().uri

    fun bodyOf(action: org.eclipse.lsp4j.CodeAction): String =
        action.edit.documentChanges.mapNotNull { it.left }.single { it.textDocument.uri == createdUri(action) }
            .edits.single().left.newText

    test("a root offers a single Project-context reaction in the sibling src/main/java") {
        val a = actionsFor("Foo").single()
        a.title shouldBe "Add Reaction"
        a.kind shouldBe CodeActionKind.Refactor
        createdUri(a) shouldBe Uris.toUri(Path.of("/ws/src/main/java/a/b/FooReaction.java"))
        val body = bodyOf(a)
        body shouldContain "package a.b;"
        body shouldContain "public class FooReaction implements Reaction<Foo, Project> {"
        body shouldContain "@BindReaction(FooReaction.class)"
    }

    test("a record offers both Project and Settings contexts") {
        val actions = actionsFor("Bar")
        actions.map { it.title } shouldBe listOf("Add Reaction (Project)", "Add Reaction (Settings)")
        bodyOf(actions[1]) shouldContain "implements Reaction<Bar, Settings>"
    }

    test("a trait offers both contexts and notes the with-fan-out") {
        bodyOf(actionsFor("T")[0]) shouldContain "fires for every root, extension, or record declared `with T`"
        actionsFor("T").map { it.title } shouldBe listOf("Add Reaction (Project)", "Add Reaction (Settings)")
    }

    test("an extension `for` a (non-Settings) root binds Project only") {
        actionsFor("OnRoot").map { it.title } shouldBe listOf("Add Reaction")
        bodyOf(actionsFor("OnRoot").single()) shouldContain "implements Reaction<OnRoot, Project>"
    }

    test("an extension `for` the bootstrap Settings root binds Settings only") {
        actionsFor("OnSettings").map { it.title } shouldBe listOf("Add Reaction")
        bodyOf(actionsFor("OnSettings").single()) shouldContain "implements Reaction<OnSettings, Settings>"
    }

    test("an extension `for` a trait can bind either context") {
        actionsFor("OnTrait").map { it.title } shouldBe listOf("Add Reaction (Project)", "Add Reaction (Settings)")
    }

    test("an extension `for` another extension can bind either context") {
        // In this test and the next, the target gives both contexts (`extensionContexts` in `AddReactionAction.kt`).
        // Here the target, `OnRoot`, is an extension of a root.
        actionsFor("OnExtension").map { it.title } shouldBe listOf("Add Reaction (Project)", "Add Reaction (Settings)")
        bodyOf(actionsFor("OnExtension")[1]) shouldContain "implements Reaction<OnExtension, Settings>"
    }

    test("an extension `for` a record can bind either context") {
        actionsFor("OnRecord").map { it.title } shouldBe listOf("Add Reaction (Project)", "Add Reaction (Settings)")
        bodyOf(actionsFor("OnRecord")[0]) shouldContain "implements Reaction<OnRecord, Project>"
    }

    test("a type alias is not a reaction target") {
        actionsFor("Baz") shouldBe emptyList()
    }

    test("no action when the cursor is not on any declaration") {
        AddReactionAction.actionsFor(file, sourceMap, Position(0, 0), sourceDir, true, index, { emptyList() }) shouldBe emptyList()
    }

    context("carrier binding") {
        test("with NO plugin descriptor, ships a bind command (empty list) that will report it unbound") {
            val a = actionsFor("Foo").single()
            a.command.command shouldBe ReactionCommands.BIND
            val args = ReactionCommands.parseBindArgs(a.command.arguments)!!
            args.classRef shouldBe ":a.b.FooReaction"
            args.descriptorUris shouldBe emptyList()
            args.todoLine shouldBe bodyOf(a).substringBefore("// TODO").count { it == '\n' }
            a.edit.documentChanges shouldHaveSize 2 // the creation of the Java file and its text
        }

        test("with ONE plugin descriptor, folds the binding into the edit and just opens") {
            val d = descriptor("com.example.lib")
            val a = actionsFor("Foo", listOf(d)).single()
            a.command.command shouldBe InlayHintCommands.GOTO
            a.edit.documentChanges shouldHaveSize 3 // the binding in the descriptor, the Java file and its text
            val descEdit = a.edit.documentChanges[0].left
            descEdit.textDocument.uri shouldBe d.uri
            descEdit.edits.single().left.newText shouldContain ":a.b.FooReaction"
        }

        test("with MANY plugin descriptors, ships a bind command listing them for the prompt") {
            val ds = listOf(descriptor("com.example.a"), descriptor("com.example.b"))
            val a = actionsFor("Foo", ds).single()
            a.command.command shouldBe ReactionCommands.BIND
            ReactionCommands.parseBindArgs(a.command.arguments)!!.descriptorUris shouldBe ds.map { it.uri }
            a.edit.documentChanges shouldHaveSize 2 // the Java file only, with the binding left to the prompt
        }
    }

    context("Java names") {
        test("a reserved-word decl escapes the FACADE reference but not the reaction class it names") {
            val a = actionsFor("record")[0]
            // The Java names follow the rule of `AddReactionAction`.
            createdUri(a) shouldBe Uris.toUri(Path.of("/ws/src/main/java/a/b/recordReaction.java"))
            ReactionCommands.parseBindArgs(a.command.arguments)!!.classRef shouldBe ":a.b.recordReaction"
            val body = bodyOf(a)
            body shouldContain "public class recordReaction implements Reaction<record_, Project> {"
            body shouldContain "public void on(record_ data, Project context, ReactionScope scope) {"
            body shouldContain "@BindReaction(recordReaction.class)"
            // The prose of the class keeps the schema's spelling.
            body shouldContain "the evaluated `record` configuration"
        }

        test("a keyword-named trait escapes its facade reference, keeping the xdl name in the note") {
            val body = bodyOf(actionsFor("for")[1])
            body shouldContain "public class forReaction implements Reaction<for_, Settings> {"
            body shouldContain "declared `with for`"
        }
    }

    test("offers Go to reaction (navigation, no edit) when the reaction file already exists") {
        val ws = tempdir().toPath()
        val src = ws.resolve("src/main/xdl")
        val existing = ws.resolve("src/main/java/a/b/FooReaction.java")
        existing.parent.toFile().mkdirs()
        existing.toFile().writeText("// already authored\n")

        val a = AddReactionAction.actionsFor(file, sourceMap, posOf("Foo"), src, true, index, { emptyList() }).single()
        a.title shouldBe "Go to reaction"
        a.edit.shouldBeNull()
        a.command.command shouldBe InlayHintCommands.GOTO
        InlayHintCommands.parseGotoArgs(a.command.arguments)!!.uri shouldBe Uris.toUri(existing)
    }

    test("plugin descriptors are read only when an Add Reaction action is offered") {
        // See `AddReactionAction.actionsFor`.
        var reads = 0
        val counted = { reads++; emptyList<ReactionBinding.Descriptor>() }
        fun actions(position: Position, dir: Path = sourceDir, createFileSupported: Boolean = true) =
            AddReactionAction.actionsFor(file, sourceMap, position, dir, createFileSupported, index, counted)

        actions(Position(0, 0)) shouldBe emptyList()               // not on a declaration
        actions(posOf("Baz")) shouldBe emptyList()                 // not a reaction target
        actions(posOf("Foo"), createFileSupported = false) shouldBe emptyList()
        val ws = tempdir().toPath()
        ws.resolve("src/main/java/a/b/FooReaction.java").apply { parent.toFile().mkdirs(); toFile().writeText("//\n") }
        actions(posOf("Foo"), dir = ws.resolve("src/main/xdl")).single().title shouldBe "Go to reaction"
        reads shouldBe 0

        actions(posOf("Bar")).map { it.title } shouldBe listOf("Add Reaction (Project)", "Add Reaction (Settings)")
        reads shouldBe 1
    }
})
