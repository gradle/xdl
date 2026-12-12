package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.ManualExecutor
import xdl.lsp.support.RecordingClient
import xdl.lsp.support.buildManifest
import xdl.lsp.support.uriOf
import xdl.lsp.support.writeSchemaFiles
import java.io.File
import java.util.concurrent.ExecutionException

/**
 * The readers of the cached tree that read only a tree current at the document's version, and the effective
 * definition and contributions exports, which evaluate the current text (`docs/specs/language-server.md` §4.4 and
 * §6.4).
 */
class CachedTreeFreshnessSpec : FunSpec({

    fun Coordinator.export(command: String, uri: String): Result<String> =
        runCatching { executeCommand(command, listOf(uri)).get() as String }

    fun Result<String>.failureMessage(): String? =
        (exceptionOrNull() as? ExecutionException)?.cause?.shouldBeInstanceOf<ResponseErrorException>()?.responseError?.message

    val exports = listOf(ExplainCommands.EFFECTIVE_JSON, ExplainCommands.CONTRIBUTIONS_JSON)

    val libSchema = "root LibA {\n  liba {\n    name: String\n    tag: String?\n  }\n}\n"
    val sUri = "file:///s.xdls"
    val cfgUri = "file:///app.xdl"

    context("the JSON exports") {
        test("an export is the tree of the current text, not the one before an edit not yet evaluated") {
            val evals = ManualExecutor()
            val fx = autoClose(CoordinatorFixture(evalExecutor = evals))
            fx.openSchema(sUri, libSchema)
            fx.open(cfgUri, "liba {\n  name \"before\"\n}\n")
            fx.awaitIdle()
            evals.runAll()

            fx.change(cfgUri, "liba {\n  name \"after\"\n  tag \"t\"\n}\n", version = 2)
            fx.awaitQueuedWork()     // the edit's evaluation is held

            val effective = fx.coordinator.export(ExplainCommands.EFFECTIVE_JSON, cfgUri).getOrThrow()
            effective shouldContain "\"after\""
            effective shouldNotContain "\"before\""
            // The contributions export carries no written value, but it carries every property.
            fx.coordinator.export(ExplainCommands.CONTRIBUTIONS_JSON, cfgUri).getOrThrow() shouldContain "\"tag\""
        }

        test("an export of a text that does not parse fails rather than export the last good tree") {
            val evals = ManualExecutor()
            val fx = autoClose(CoordinatorFixture(evalExecutor = evals))
            fx.openSchema(sUri, libSchema)
            fx.open(cfgUri, "liba {\n  name \"before\"\n}\n")
            fx.awaitIdle()
            evals.runAll()

            fx.change(cfgUri, "liba {\n  name \"after\"\n", version = 2)    // an unclosed body, which gives no tree
            fx.awaitQueuedWork()
            evals.runAll()

            for (command in exports) {
                withClue(command) {
                    fx.coordinator.export(command, cfgUri).failureMessage() shouldBe "no effective definition for this document"
                }
            }
        }

        test("an export reads the defaults of the current host text, though its own text did not change") {
            val evals = ManualExecutor()
            val fx = autoClose(CoordinatorFixture(evalExecutor = evals))
            val ws = tempdir().realpathed()
            val schemaFile = writeSchemaFiles(
                ws,
                "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "root JavaLibrary {\n  javaLib {\n    name: String\n    version: String?\n  }\n}\n",
            )
            fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile)))
            fx.awaitIdle()
            evals.runAll()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { version \"1.0\" }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()
            evals.runAll()

            // The host's edit evaluates the app again at the app's version, and the evaluation is held.
            fx.change(settingsUri, "settings {\n  defaults [\n    javaLib { version \"2.0\" }\n  ]\n}\n", version = 2)
            fx.awaitQueuedWork()

            for (command in exports) {
                withClue(command) {
                    val json = fx.coordinator.export(command, appUri).getOrThrow()
                    json shouldContain "2.0"
                    json shouldNotContain "1.0"
                }
            }
        }
    }

    context("rename and the quick fixes, after a schema change the text did not see") {
        test("a block name made ambiguous by another schema is not renamed through the tree from before") {
            val fx = autoClose(CoordinatorFixture())
            val cfg = "file:///lib.xdl"
            fx.openSchema("file:///a.xdls", "package a\n\nroot Lib {\n  lib {\n    version: Int\n  }\n}\n")
            fx.open(cfg, "lib {\n}\n")
            fx.awaitIdle()
            val onHead = Position(0, 1)
            val onHeadRange = Range(onHead, onHead)
            fun actions() = fx.coordinator.computeCodeActions(cfg, CodeActionContext(emptyList()), onHeadRange).map { it.title }
            withClue("precondition: 'lib' names a.Lib, so its block name renames and the missing property is offered") {
                fx.coordinator.computePrepareRename(cfg, onHead).shouldNotBeNull()
                actions() shouldContain "Add missing 'version'"
            }

            // Another package declares the block name too. The head `lib` is then ambiguous, and the same text at
            // the same version evaluates to no tree.
            fx.openSchema("file:///b.xdls", "package b\n\nroot Lib {\n  lib {\n    name: String?\n  }\n}\n")
            fx.awaitIdle()
            withClue("precondition: the configuration reports the ambiguity") {
                fx.client.latestDiagnostics(cfg).map { Diagnostics.messageText(it) }
                    .any { it.startsWith("ambiguous block name 'lib'") } shouldBe true
            }

            // The tree from before would rename the block name of `a.Lib` and settle the ambiguity for the author.
            // Read from the text, the head is ambiguous, and the rename refuses it.
            val edit = fx.coordinator.computeRename(cfg, onHead, "app").get()
            (edit.changes ?: emptyMap()).shouldBe(emptyMap())
            fx.coordinator.computePrepareRename(cfg, onHead).shouldBeNull()
            actions() shouldNotContain "Add missing 'version'"
        }

        test("a block name renamed from its schema leaves a configuration whose head it made ambiguous alone") {
            val fx = autoClose(CoordinatorFixture(RecordingClient(messageRequestChoice = Coordinator.RENAME_APPLY)))
            val aUri = "file:///a.xdls"
            val cfg = "file:///lib.xdl"
            fx.openSchema(aUri, "package a\n\nroot Lib {\n  lib {\n    version: Int?\n  }\n}\n")
            fx.open(cfg, "lib {\n}\n")
            fx.awaitIdle()
            val onBlockName = Position(3, 3)
            withClue("precondition: the configuration's head is an occurrence of a.Lib's block name") {
                fx.coordinator.computeRename(aUri, onBlockName, "app").get().changes.keys shouldContain cfg
            }

            fx.openSchema("file:///b.xdls", "package b\n\nroot Lib {\n  lib {\n    name: String?\n  }\n}\n")
            fx.awaitIdle()

            // The head `lib` names neither root now, and a rewrite of it would settle the ambiguity for `a.Lib`. The
            // configuration mentions the name and has no tree, so the rename asks before it leaves the head alone.
            val edit = fx.coordinator.computeRename(aUri, onBlockName, "app").get()
            edit.changes.keys shouldNotContain cfg
            edit.changes.keys shouldContain aUri
            fx.client.lastMessageRequest().shouldNotBeNull().message shouldContain "lib.xdl"
        }
    }

    context("inlay hints and composition lenses") {
        val ghostSchema = "root LibA {\n  liba {\n    required: Int\n    version: String = \"1.0\"\n  }\n}\n"

        fun CoordinatorFixture.ghostChips(uri: String): List<String> {
            coordinator.setInlayHintClasses(setOf(InlayHintProvider.Class.Defaults))
            return coordinator.computeInlayHints(uri).map { h ->
                if (h.label.isRight) h.label.right.joinToString("") { it.value } else h.label.left
            }
        }

        test("inlay hints paint nothing for a text that parses but has no tree") {
            val fx = autoClose(CoordinatorFixture())
            fx.openSchema(sUri, ghostSchema)
            fx.open(cfgUri, "liba {\n  required 1\n}\n")
            fx.awaitIdle()
            withClue("precondition: the schema default is a ghost chip") { fx.ghostChips(cfgUri).shouldNotBeEmpty() }

            fx.change(cfgUri, "nope {\n  required 1\n}\n", version = 2)    // an unknown root, which gives no tree
            fx.awaitIdle()

            fx.ghostChips(cfgUri).shouldBeEmpty()
        }

        test("inlay hints do not paint the tree of the previous text when the wait for the edit gives up") {
            val evals = ManualExecutor()
            val fx = autoClose(CoordinatorFixture(evalExecutor = evals))
            fx.coordinator.currentEvalTimeoutMillis = 50
            fx.openSchema(sUri, ghostSchema)
            fx.open(cfgUri, "liba {\n  required 1\n}\n")
            fx.awaitIdle()
            evals.runAll()
            withClue("precondition: the schema default is a ghost chip") { fx.ghostChips(cfgUri).shouldNotBeEmpty() }

            // The text writes `version` now, where the previous tree has a ghost property.
            fx.change(cfgUri, "liba {\n  required 1\n  version \"2.0\"\n}\n", version = 2)
            fx.awaitQueuedWork()     // the edit's evaluation is held past the wait

            fx.ghostChips(cfgUri).shouldBeEmpty()
        }

        test("a composition lens is not offered from the tree of a text that has none") {
            val fx = autoClose(CoordinatorFixture())
            val ws = tempdir().realpathed()
            val schemaFile = writeSchemaFiles(
                ws,
                "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "root JavaLibrary {\n  javaLib {\n    name: String\n    tags: [String]?\n  }\n}\n",
            )
            fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile)))
            fx.awaitIdle()
            fx.coordinator.setCompositionCodeLensEnabled(true)
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"a\"] } }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { append [\"b\"] }\n}\n")
            fx.awaitIdle()
            withClue("precondition: the composed property has its lens") { fx.coordinator.computeCodeLenses(appUri).shouldNotBeEmpty() }

            fx.change(appUri, "nope {\n  name \"app\"\n  tags { append [\"b\"] }\n}\n", version = 2)
            fx.awaitIdle()

            fx.coordinator.computeCodeLenses(appUri).shouldBeEmpty()
        }
    }

    context("the views of the tree") {
        fun noTreeFixture(): CoordinatorFixture {
            val fx = autoClose(CoordinatorFixture())
            fx.openSchema(sUri, libSchema)
            fx.open(cfgUri, "liba {\n  name \"before\"\n}\n")
            fx.awaitIdle()
            return fx
        }

        /** Changes the head of `cfgUri` to an unknown root, so that its text evaluates to no tree. */
        fun CoordinatorFixture.evaluateToNoTree() {
            change(cfgUri, "nope {\n  name \"before\"\n}\n", version = 2)
            awaitIdle()
        }

        test("explain value explains nothing from the tree of a text that has none") {
            val fx = noTreeFixture()
            val onName = Position(1, 3)
            withClue("precondition: the property is explained") { fx.explainValue(cfgUri, onName) shouldContain "before" }

            fx.evaluateToNoTree()

            fx.explainValue(cfgUri, onName) shouldBe ExplainValueRenderer.NOTHING_TO_EXPLAIN
        }

        test("the effective definition is not shown from the tree of a text that has none") {
            val fx = noTreeFixture()
            withClue("precondition: the effective definition is shown") { fx.showEffectiveDefinition(cfgUri) shouldContain "before" }

            fx.evaluateToNoTree()

            fx.showEffectiveDefinition(cfgUri) shouldBe ExplainValueRenderer.NOTHING_TO_EXPLAIN
        }

        test("the effective definition lens is not offered from the tree of a text that has none") {
            val fx = noTreeFixture()
            fx.coordinator.setDocumentEffectiveDefinitionLensEnabled(true)
            withClue("precondition: the lens is offered") { fx.coordinator.computeCodeLenses(cfgUri).shouldNotBeEmpty() }

            fx.evaluateToNoTree()

            fx.coordinator.computeCodeLenses(cfgUri).shouldBeEmpty()
        }

        test("a catalog lists the declarations of the current universe once the text no longer evaluates") {
            // A second root makes the block name ambiguous, and the tree of the text is the one from before.
            val fx = noTreeFixture()
            fx.openSchema("file:///b.xdls", "package b\nroot LibB {\n  liba {\n    name: String\n  }\n}\n")
            fx.awaitIdle()
            withClue("precondition: the text no longer evaluates") {
                fx.explainValue(cfgUri, Position(1, 3)) shouldBe ExplainValueRenderer.NOTHING_TO_EXPLAIN
            }

            fx.coordinator.export(ExplainCommands.CATALOG_JSON, cfgUri).getOrThrow() shouldContain "b.LibB"
        }
    }
})
