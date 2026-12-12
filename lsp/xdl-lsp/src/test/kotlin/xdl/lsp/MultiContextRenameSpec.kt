package xdl.lsp

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import xdl.lsp.support.RecordingClient
import xdl.lsp.internal.Uris
import java.io.File

/**
 * Rename and find-references across the schema contexts of a workspace (see `assembleFanOut` in `Coordinator.kt`).
 * The edits reach every context that holds the declaring document, and the configurations on disk that a context
 * claims, closed ones included. They do not reach another context that uses the same name for another declaration.
 * A rename refuses with an error when a context holds a read-only copy of the declaring schema.
 */
class MultiContextRenameSpec : FunSpec({

    val schemaText = "root Lib {\n  lib {\n    version: Int\n  }\n}\n"

    fun uriOf(f: File): String = Uris.toUri(f.toPath())
    fun write(ws: File, rel: String, text: String): File =
        File(ws, rel).apply { parentFile.mkdirs(); writeText(text) }

    /** A coordinator whose [client] gets only the messages of the window, such as the dialog of a rename. */
    class Fixture(val client: RecordingClient = RecordingClient()) {
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val store = DocumentStore()
        val coordinator =
            Coordinator(store, pool, contexts, DiagnosticsPublisher { null }, window = WindowClient { client })
        fun awaitIdle() = check(coordinator.awaitIdle()) { "coordinator did not go idle" }
    }

    fun libManifest(id: String, dir: File, source: File) = ContextManifest(
        id = id, displayName = id, kind = "schemaSources",
        selectors = listOf(FileSelector.SchemaSources(dir.toPath(), listOf("*.xdls", "*.xdl"))),
        members = listOf(MemberRef(uriOf(source), readOnly = false)),
    )

    fun consumerManifest(id: String, root: File, vararg members: MemberRef) = ContextManifest(
        id = id, displayName = id, kind = "buildScripts",
        selectors = listOf(FileSelector.ConfigScripts(root.toPath())),
        members = members.toList(),
    )

    test("rename spans the declaring source, open consumer configs, and CLOSED on-disk consumer configs") {
        val ws = tempdir().realpathed()
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val source = write(ws, "lib/src/main/xdl/lib.xdls", schemaText)
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }
        val openConfig = write(ws, "consumer/settings.gradle.xdl", "lib {\n  version 17\n}\n")
        val closedConfig = write(ws, "consumer/app/build.gradle.xdl", "lib {\n  version 21\n}\n")

        val fx = Fixture()
        fx.coordinator.commitManifests(
            "gradle", listOf(
                libManifest("schemas:lib", libDir, source),
                consumerManifest(
                    "build:consumer", consumerRoot,
                    MemberRef(uriOf(source), readOnly = false),
                ),
            )
        )
        fx.coordinator.onDidOpen(TextDocumentItem(uriOf(openConfig), "xdl", 1, openConfig.readText()))
        fx.awaitIdle()

        // Find-references reads the state before the rename, which changes the pooled schema.
        val refs = fx.coordinator.computeReferences(uriOf(source), Position(1, 3), includeDeclaration = true)
        refs.map { it.uri }.toSet() shouldBe setOf(uriOf(source), uriOf(openConfig), uriOf(closedConfig))

        // On the block name `lib` in the schema's body, at line 1, columns 2 to 5.
        val edit = fx.coordinator.computeRename(uriOf(source), Position(1, 3), "corelib").get()
        edit.changes.keys shouldBe setOf(uriOf(source), uriOf(openConfig), uriOf(closedConfig))
    }

    /**
     * A schema with an extension, for a plugin's `src/main/xdl`, beside the plugin's `<plugin-id>.xdl` descriptor. The
     * plugin-sources selector claims the descriptor too, and a rename reads it from disk while it is closed.
     */
    val extDefaultsSchema =
        "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
            "root Service with Component {\n  service {\n    port: Int\n  }\n}\n" +
            "trait Component { tag: String? }\n" +
            "extension Metrics for Component {\n  metrics {\n    enabled: Bool?\n  }\n}\n"

    test("an extension rename reaches a CLOSED <plugin-id>.xdl defaults head in its plugin-sources dir") {
        val ws = tempdir().realpathed()
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val source = write(ws, "lib/src/main/xdl/lib.xdls", extDefaultsSchema)
        // The plugin's descriptor beside its schema, never opened.
        val descriptor = write(
            ws, "lib/src/main/xdl/my-plugin.xdl",
            "settings {\n  defaults [\n    metrics { enabled true }\n  ]\n}\n",
        )

        val fx = Fixture()
        fx.coordinator.commitManifests("gradle", listOf(libManifest("schemas:lib", libDir, source)))
        fx.awaitIdle()

        // Find-references, on the state before the rename, finds the occurrence in the closed descriptor.
        val refs = fx.coordinator.computeReferences(uriOf(source), Position(12, 4), includeDeclaration = false)
        (uriOf(descriptor) in refs.map { it.uri }) shouldBe true

        // The rename of the block name `metrics` at its declaration, on line 12.
        val edit = fx.coordinator.computeRename(uriOf(source), Position(12, 4), "gauges").get()
        edit.changes.keys shouldBe setOf(uriOf(source), uriOf(descriptor))
        // The rule head `metrics` of the descriptor, at line 2, column 4.
        val descriptorEdits = edit.changes[uriOf(descriptor)]!!
        descriptorEdits.map { it.newText to it.range.start } shouldBe listOf("gauges" to Position(2, 4))
    }

    test("an unrelated context reusing the same block name is never touched") {
        val ws = tempdir().realpathed()
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val source = write(ws, "lib/src/main/xdl/lib.xdls", schemaText)
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }
        write(ws, "consumer/settings.gradle.xdl", "lib {\n  version 17\n}\n")

        // Another build, whose schema uses the block name `lib` for a declaration of another qname.
        val otherDir = File(ws, "other/src/main/xdl").apply { mkdirs() }
        val otherSchema = write(
            ws, "other/src/main/xdl/other.xdls",
            "package com.other\n\nroot OtherLib {\n  lib {\n    version: Int\n  }\n}\n",
        )
        val otherRoot = File(ws, "other").apply { mkdirs() }
        val otherConfig = write(ws, "other/settings.gradle.xdl", "lib {\n  version 8\n}\n")

        val fx = Fixture()
        fx.coordinator.commitManifests(
            "gradle", listOf(
                libManifest("schemas:lib", libDir, source),
                consumerManifest(
                    "build:consumer", consumerRoot,
                    MemberRef(uriOf(source), readOnly = false),
                ),
                libManifest("schemas:other", otherDir, otherSchema),
                consumerManifest(
                    "build:other", otherRoot,
                    MemberRef(uriOf(otherSchema), readOnly = false),
                ),
            )
        )
        fx.coordinator.onDidOpen(TextDocumentItem(uriOf(otherConfig), "xdl", 1, otherConfig.readText()))
        fx.awaitIdle()

        val edit = fx.coordinator.computeRename(uriOf(source), Position(1, 3), "corelib").get()
        // The configuration of `build:other` spells `lib`, and its universe does not hold the renamed declaration.
        (uriOf(otherConfig) in edit.changes.keys) shouldBe false
        (uriOf(otherSchema) in edit.changes.keys) shouldBe false
    }

    /**
     * A workspace whose open configuration has the text [brokenText], which does not parse while its file does, and a
     * client that answers the dialog of a rename with [choose]. The fan-out holds no configuration that does not
     * parse, and the rename reports the ones that mention its name (see `renamePartialGuard` in `Coordinator.kt`).
     */
    fun brokenBufferFixture(ws: File, brokenText: String, choose: String?): Triple<Fixture, File, File> {
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val source = write(ws, "lib/src/main/xdl/lib.xdls", schemaText)
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }
        val openConfig = write(ws, "consumer/settings.gradle.xdl", "lib {\n  version 17\n}\n")
        val closedConfig = write(ws, "consumer/app/build.gradle.xdl", "lib {\n  version 21\n}\n")

        val fx = Fixture(RecordingClient(messageRequestChoice = choose))
        fx.coordinator.commitManifests(
            "gradle", listOf(
                libManifest("schemas:lib", libDir, source),
                consumerManifest(
                    "build:consumer", consumerRoot,
                    MemberRef(uriOf(source), readOnly = false),
                ),
            )
        )
        // The buffer differs from the file and does not parse, as in the middle of an edit.
        fx.coordinator.onDidOpen(TextDocumentItem(uriOf(openConfig), "xdl", 1, brokenText))
        fx.awaitIdle()
        return Triple(fx, openConfig, closedConfig)
    }

    /** A buffer that does not parse and still spells `lib`. */
    val brokenMentioning = "lib {\n  version 17\n"

    test("a broken open buffer MENTIONING the symbol is reported as skipped, and Apply omits it") {
        val ws = tempdir().realpathed()
        val (fx, openConfig, closedConfig) =
            brokenBufferFixture(ws, brokenMentioning, choose = "Apply")
        val source = File(ws, "lib/src/main/xdl/lib.xdls")

        // Find-references, on the state before the rename, leaves out the open buffer that does not parse.
        val refs = fx.coordinator.computeReferences(uriOf(source), Position(1, 3), includeDeclaration = false)
        (uriOf(openConfig) in refs.map { it.uri }) shouldBe false

        val edit = fx.coordinator.computeRename(uriOf(source), Position(1, 3), "corelib").get()

        // The rename asks the user, since it does not reach this buffer.
        fx.client.lastMessageRequest().shouldNotBeNull()
        fx.client.lastMessageRequest()!!.message shouldContain "settings.gradle.xdl"
        // After the confirmation, the edit applies, and does not edit the buffer (see `renamePartialGuard` in
        // `Coordinator.kt`).
        (uriOf(openConfig) in edit.changes.keys) shouldBe false
        (uriOf(closedConfig) in edit.changes.keys) shouldBe true
    }

    test("declining the broken-buffer confirmation yields an empty edit") {
        val ws = tempdir().realpathed()
        val (fx, _, _) = brokenBufferFixture(ws, brokenMentioning, choose = "Cancel")
        val source = File(ws, "lib/src/main/xdl/lib.xdls")

        val edit = fx.coordinator.computeRename(uriOf(source), Position(1, 3), "corelib").get()

        fx.client.lastMessageRequest().shouldNotBeNull() // the dialog was shown
        edit.changes shouldBe emptyMap()
    }

    test("a broken open buffer that does NOT mention the symbol is skipped silently — no nag") {
        val ws = tempdir().realpathed()
        // A buffer that does not parse and does not mention the renamed name.
        val (fx, openConfig, closedConfig) =
            brokenBufferFixture(ws, "other {\n  count 3\n", choose = "Apply")
        val source = File(ws, "lib/src/main/xdl/lib.xdls")

        val edit = fx.coordinator.computeRename(uriOf(source), Position(1, 3), "corelib").get()

        fx.client.lastMessageRequest().shouldBeNull()
        (uriOf(openConfig) in edit.changes.keys) shouldBe false
        // The closed configuration is edited from disk, with no dialog.
        (uriOf(closedConfig) in edit.changes.keys) shouldBe true
    }

    test("a CLOSED disk config that fails to parse is reported as skipped too") {
        val ws = tempdir().realpathed()
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val source = write(ws, "lib/src/main/xdl/lib.xdls", schemaText)
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }
        val closedConfig = write(ws, "consumer/app/build.gradle.xdl", "lib {\n  version 21\n}\n")
        // A file that was never opened and does not parse, which the fan-out leaves out as it does such a buffer.
        val brokenOnDisk = write(ws, "consumer/other/broken.gradle.xdl", "lib {\n  version 9\n")

        val fx = Fixture(RecordingClient(messageRequestChoice = "Apply"))
        fx.coordinator.commitManifests(
            "gradle", listOf(
                libManifest("schemas:lib", libDir, source),
                consumerManifest(
                    "build:consumer", consumerRoot,
                    MemberRef(uriOf(source), readOnly = false),
                ),
            )
        )
        fx.awaitIdle()

        val edit = fx.coordinator.computeRename(uriOf(source), Position(1, 3), "corelib").get()

        fx.client.lastMessageRequest().shouldNotBeNull()
        fx.client.lastMessageRequest()!!.message shouldContain "broken.gradle.xdl"
        (uriOf(brokenOnDisk) in edit.changes.keys) shouldBe false
        (uriOf(closedConfig) in edit.changes.keys) shouldBe true
    }

    test("a same-simple-name declaration in a consumer-only member resolves in ITS universe — never rewritten") {
        val ws = tempdir().realpathed()
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val libSource = write(ws, "lib/src/main/xdl/lib.xdls", "package lib\n\nrecord Foo {\n  x: Int\n}\n")
        // The consuming build's schema declares another `Foo` and names it by its simple name, which resolves in its
        // own package first, to `own.Foo`.
        val ownDir = File(ws, "own/src/main/xdl").apply { mkdirs() }
        val ownSource = write(
            ws, "own/src/main/xdl/own.xdls",
            "package own\n\nrecord Foo {\n  y: Int\n}\n\nrecord Holder {\n  foo: Foo\n}\n",
        )
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }

        val fx = Fixture()
        fx.coordinator.commitManifests(
            "gradle", listOf(
                libManifest("schemas:lib", libDir, libSource),
                libManifest("schemas:own", ownDir, ownSource),
                consumerManifest(
                    "build:consumer", consumerRoot,
                    MemberRef(uriOf(libSource), readOnly = false),
                    MemberRef(uriOf(ownSource), readOnly = false),
                ),
            )
        )
        fx.awaitIdle()

        // Find-references, on the state before the rename, resolves `Foo` in the universe of `own.xdls`, and finds no
        // reference to `lib.Foo`.
        val refs = fx.coordinator.computeReferences(uriOf(libSource), Position(2, 8), includeDeclaration = false)
        refs.map { it.uri }.toSet() shouldBe emptySet<String>()

        // The rename of `lib.Foo` at its declaration. The fan-out walks `own.xdls`, a member of `build:consumer`, and
        // resolves its `Foo` in the universe of `own.xdls`, not in the universe of the request, which has no `own.Foo`.
        val edit = fx.coordinator.computeRename(uriOf(libSource), Position(2, 8), "Bar").get()
        edit.changes.keys shouldBe setOf(uriOf(libSource))
    }

    test("an unmapped read-only twin in a consumer context refuses the rename with an explanatory error") {
        val ws = tempdir().realpathed()
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val source = write(ws, "lib/src/main/xdl/lib.xdls", schemaText)
        // The consuming context holds an extracted read-only copy of the schema, which no substitution maps.
        val extract = write(ws, "cache/lib-extract.xdls", schemaText)
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }
        write(ws, "consumer/settings.gradle.xdl", "lib {\n  version 17\n}\n")

        val fx = Fixture()
        fx.coordinator.commitManifests(
            "gradle", listOf(
                libManifest("schemas:lib", libDir, source),
                consumerManifest(
                    "build:consumer", consumerRoot,
                    MemberRef(uriOf(extract), readOnly = true),
                ),
            )
        )
        fx.awaitIdle()

        val thrown = shouldThrow<ResponseErrorException> {
            fx.coordinator.computeRename(uriOf(source), Position(1, 3), "corelib")
        }
        thrown.responseError.message.contains("read-only") shouldBe true
    }

    test("find-references over many closed disk configs stays complete and order-deterministic") {
        // Six configurations that are never opened, which the fan-out reads on several threads of its pool (see
        // `assembleFanOut` in `Coordinator.kt`).
        val ws = tempdir().realpathed()
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val source = write(ws, "lib/src/main/xdl/lib.xdls", schemaText)
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }
        val closedConfigs = (0 until 6).map { i ->
            write(ws, "consumer/app$i/build.gradle.xdl", "lib {\n  version $i\n}\n")
        }

        val fx = Fixture()
        fx.coordinator.commitManifests(
            "gradle", listOf(
                libManifest("schemas:lib", libDir, source),
                consumerManifest(
                    "build:consumer", consumerRoot,
                    MemberRef(uriOf(source), readOnly = false),
                ),
            )
        )
        fx.awaitIdle()

        val expectedUris = setOf(uriOf(source)) + closedConfigs.map { uriOf(it) }.toSet()

        val first = fx.coordinator.computeReferences(uriOf(source), Position(1, 3), includeDeclaration = true)
        first.map { it.uri }.toSet() shouldBe expectedUris

        val second = fx.coordinator.computeReferences(uriOf(source), Position(1, 3), includeDeclaration = true)
        // The same list in the same order, the order of the paths (see `assembleFanOut` in `Coordinator.kt`).
        second shouldBe first
    }
})
