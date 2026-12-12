package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.MessageType
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.services.LanguageClient
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The diagnostics of a schema by its writability and by the contexts that hold it, as `computeMergedSchemaDiagnostics`
 * in `Coordinator.kt` merges them. It also checks the cause of a failed registry build on the configs of its context
 * (`prepareXdlEval`), and the window message when no config is open (`surfaceSwallowedRegistryFailures`).
 */
class DiagnosticsPolicySpec : FunSpec({

    class RecordingClient : LanguageClient {
        val published = ConcurrentHashMap<String, CopyOnWriteArrayList<List<Diagnostic>>>()
        override fun publishDiagnostics(params: PublishDiagnosticsParams) {
            published.getOrPut(params.uri) { CopyOnWriteArrayList() }.add(params.diagnostics.toList())
        }
        val messages = CopyOnWriteArrayList<MessageParams>()
        override fun telemetryEvent(o: Any?) {}
        override fun logMessage(m: MessageParams?) {}
        override fun showMessage(m: MessageParams?) { m?.let { messages += it } }
        override fun showMessageRequest(p: ShowMessageRequestParams?): CompletableFuture<MessageActionItem> =
            CompletableFuture.completedFuture(null)
        fun latest(uri: String): List<Diagnostic>? = published[uri]?.lastOrNull()
        fun publishCount(uri: String): Int = published[uri]?.size ?: 0
    }

    class Fixture {
        val client = RecordingClient()
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val store = DocumentStore()
        val coordinator = Coordinator(store, pool, contexts, DiagnosticsPublisher { client }, window = WindowClient { client })
        fun awaitIdle() = check(coordinator.awaitIdle()) { "coordinator did not go idle" }
    }

    fun uriOf(f: File): String = f.toPath().toUri().toString()
    fun write(ws: File, rel: String, text: String): File =
        File(ws, rel).apply { parentFile.mkdirs(); writeText(text) }

    fun member(f: File, readOnly: Boolean) = MemberRef(uriOf(f), readOnly = readOnly)

    test("read-only schema noise is suppressed by default and published when the flag is off") {
        val ws = tempdir().realpathed()
        val root = File(ws, "build").apply { mkdirs() }
        val broken = write(ws, "cache/broken.xdls", "root {")  // a root with no name
        val manifest = ContextManifest(
            id = "build:x", displayName = ":x settings", kind = "buildScripts",
            selectors = listOf(FileSelector.ConfigScripts(root.toPath())),
            members = listOf(member(broken, readOnly = true)),
        )

        val fx = Fixture()
        fx.coordinator.commitManifests("gradle", listOf(manifest))
        fx.awaitIdle()
        fx.client.publishCount(uriOf(broken)) shouldBe 0

        val fx2 = Fixture()
        fx2.coordinator.setSuppressReadOnlySchemaDiagnostics(false)
        fx2.coordinator.commitManifests("gradle", listOf(manifest))
        fx2.awaitIdle()
        fx2.client.latest(uriOf(broken))!!.single().severity shouldBe DiagnosticSeverity.Error
    }

    test("an R-class failure in a read-only schema projects its cause onto the context's open configs") {
        val ws = tempdir().realpathed()
        val root = File(ws, "build").apply { mkdirs() }
        // Two read-only schemas that declare one root, so that the registry build fails.
        val one = write(ws, "cache/one.xdls", "root Lib {\n  lib {\n  }\n}\n")
        val two = write(ws, "cache/two.xdls", "root Lib {\n  lib {\n  }\n}\n")
        val manifest = ContextManifest(
            id = "build:x", displayName = ":x settings", kind = "buildScripts",
            selectors = listOf(FileSelector.ConfigScripts(root.toPath())),
            members = listOf(member(one, readOnly = true), member(two, readOnly = true)),
        )

        val fx = Fixture()
        fx.coordinator.commitManifests("gradle", listOf(manifest))
        val config = uriOf(File(root, "settings.gradle.xdl"))
        fx.coordinator.onDidOpen(TextDocumentItem(config, "xdl", 1, "lib {\n}\n"))
        fx.awaitIdle()

        val diags = fx.client.latest(config)!!
        val cause = diags.singleOrNull {
            it.source == "xdl-context" && Diagnostics.messageText(it).contains(":x settings")
        }
        check(cause != null) { "expected a registry-failure cause diagnostic; got $diags" }
        Diagnostics.messageText(cause).contains("in read-only schema") shouldBe true
        fx.client.publishCount(uriOf(one)) shouldBe 0
        fx.client.publishCount(uriOf(two)) shouldBe 0

        // The related information is at the second declaration, in `two`.
        val related = cause.relatedInformation
        check(related != null) { "expected relatedInformation on the read-only registry-failure cause; diagnostic was $cause" }
        related.size shouldBe 1
        related.single().location.uri shouldBe uriOf(two)
        (related.single().location.range.start != related.single().location.range.end) shouldBe true
        related.single().message.contains("duplicate declaration") shouldBe true
    }

    test("an R-class failure in a WRITABLE schema also gets a cause with related info (D1)") {
        val ws = tempdir().realpathed()
        val root = File(ws, "build").apply { mkdirs() }
        // Two writable schemas that declare one root. A duplicate declaration fails the registry build, where a
        // duplicate import is only a warning.
        val one = write(ws, "cache/one.xdls", "root Lib {\n  lib {\n  }\n}\n")
        val two = write(ws, "cache/two.xdls", "root Lib {\n  lib {\n  }\n}\n")
        val manifest = ContextManifest(
            id = "build:x", displayName = ":x settings", kind = "buildScripts",
            selectors = listOf(FileSelector.ConfigScripts(root.toPath())),
            members = listOf(member(one, readOnly = false), member(two, readOnly = false)),
        )

        val fx = Fixture()
        fx.coordinator.commitManifests("gradle", listOf(manifest))
        val config = uriOf(File(root, "settings.gradle.xdl"))
        fx.coordinator.onDidOpen(TextDocumentItem(config, "xdl", 1, "lib {\n}\n"))
        fx.awaitIdle()

        val diags = fx.client.latest(config)!!

        // The config keeps its own error for the unknown root (see `prepareXdlEval` in `Coordinator.kt`).
        diags.any {
            it.source == Diagnostics.SOURCE_XDL_EVAL && Diagnostics.messageText(it).contains("not a valid root")
        } shouldBe true

        val causes = diags.filter {
            it.source == "xdl-context" && Diagnostics.messageText(it).contains(":x settings")
        }
        causes.size shouldBe 1
        val cause = causes.single()
        cause.severity shouldBe DiagnosticSeverity.Error
        Diagnostics.messageText(cause).contains("in schema") shouldBe true
        Diagnostics.messageText(cause).contains("read-only") shouldBe false

        // The related information is at the second declaration, in `two`.
        val related = cause.relatedInformation
        check(related != null) { "expected relatedInformation on the writable registry-failure cause; diagnostic was $cause" }
        related.size shouldBe 1
        related.single().location.uri shouldBe uriOf(two)
        (related.single().location.range.start != related.single().location.range.end) shouldBe true
        related.single().message.contains("duplicate declaration") shouldBe true

        // A writable schema publishes its own error, unlike the read-only schemas of the test above.
        fx.client.publishCount(uriOf(two)) shouldNotBe 0
    }

    test("a consumer-only error on a WRITABLE schema lands on that schema, tagged with the consumer context") {
        val ws = tempdir().realpathed()
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val source = write(ws, "lib/src/main/xdl/lib.xdls", "root Lib {\n  lib {\n  }\n}\n")
        val extract = write(ws, "cache/dep.xdls", "root Lib {\n  lib {\n  }\n}\n")
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }

        val libContext = ContextManifest(
            id = "schemas:lib", displayName = ":lib schemas", kind = "schemaSources",
            selectors = listOf(FileSelector.SchemaSources(libDir.toPath(), listOf("*.xdls", "*.xdl"))),
            members = listOf(member(source, readOnly = false)),
        )
        // The consumer lists the extract first, so that the registry reports the duplicate declaration in the source
        // schema, the second one.
        val consumerContext = ContextManifest(
            id = "build:consumer", displayName = ":consumer settings", kind = "buildScripts",
            selectors = listOf(FileSelector.ConfigScripts(consumerRoot.toPath())),
            members = listOf(member(extract, readOnly = true), member(source, readOnly = false)),
        )

        val fx = Fixture()
        fx.coordinator.commitManifests("gradle", listOf(libContext, consumerContext))
        fx.awaitIdle()

        val sourceDiags = fx.client.latest(uriOf(source))!!
        sourceDiags.size shouldBe 1
        Diagnostics.messageText(sourceDiags.single()).startsWith("[:consumer settings]") shouldBe true
    }

    test("a PARSE error in a schema shared across contexts publishes once, untagged (F10)") {
        val ws = tempdir().realpathed()
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        // A writable schema that does not parse, a member of two contexts, whose home is the context of its
        // `SchemaSources` selector.
        val schema = write(ws, "lib/src/main/xdl/lib.xdls", "root Lib {")
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }

        val fx = Fixture()
        fx.coordinator.commitManifests(
            "gradle", listOf(
                ContextManifest(
                    id = "schemas:lib", displayName = ":lib schemas", kind = "schemaSources",
                    selectors = listOf(FileSelector.SchemaSources(libDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    members = listOf(member(schema, readOnly = false)),
                ),
                ContextManifest(
                    id = "build:consumer", displayName = ":consumer settings", kind = "buildScripts",
                    selectors = listOf(FileSelector.ConfigScripts(consumerRoot.toPath())),
                    members = listOf(member(schema, readOnly = false)),
                ),
            )
        )
        fx.awaitIdle()

        // See `computeMergedSchemaDiagnostics` in `Coordinator.kt` for why a parse error is published once.
        val published = fx.client.latest(uriOf(schema))!!
        published.size shouldBe 1
        published.single().source shouldBe Diagnostics.SOURCE_XDLS_PARSE
        Diagnostics.messageText(published.single()).startsWith("[") shouldBe false
    }

    test("a read-only but NOT provider-ingested schema still publishes its diagnostics (m1)") {
        val ws = tempdir().realpathed()
        val schema = write(ws, "lib/broken.xdls", "root Lib {") // a body with no closing brace
        val root = File(ws, "build").apply { mkdirs() }

        val fx = Fixture()
        // A schema that a folder scan found on a read-only mount, then a member of a build. It is read-only, and no
        // manifest commit added it to the pool (see `DocumentPool.Entry.providerIngested`).
        fx.pool.upsert(uriOf(schema), schema.readText(), readOnly = true)
        fx.coordinator.commitManifests(
            "gradle", listOf(
                ContextManifest(
                    id = "build:x", displayName = ":x", kind = "buildScripts",
                    selectors = listOf(FileSelector.ConfigScripts(root.toPath())),
                    members = listOf(member(schema, readOnly = true)),
                ),
            )
        )
        fx.awaitIdle()
        fx.client.latest(uriOf(schema))?.isNotEmpty() shouldBe true
    }

    test("a writable schema's diagnostics are withdrawn when it transitions to read-only (m8)") {
        val ws = tempdir().realpathed()
        val schema = write(ws, "cache/dep.xdls", "root Lib {") // a body with no closing brace
        val root = File(ws, "build").apply { mkdirs() }
        fun manifest(ro: Boolean) = ContextManifest(
            id = "build:x", displayName = ":x", kind = "buildScripts",
            selectors = listOf(FileSelector.ConfigScripts(root.toPath())),
            members = listOf(member(schema, readOnly = ro)),
        )

        val fx = Fixture()
        // A writable member.
        fx.coordinator.commitManifests("gradle", listOf(manifest(ro = false)))
        fx.awaitIdle()
        fx.client.latest(uriOf(schema))!!.isNotEmpty() shouldBe true

        // The same member, read-only. The diagnostics published before are withdrawn.
        fx.coordinator.commitManifests("gradle", listOf(manifest(ro = true)))
        fx.awaitIdle()
        fx.client.latest(uriOf(schema)) shouldBe emptyList()
    }

    test("a registry bricked by read-only schemas with NO open config surfaces a window message (m11)") {
        val ws = tempdir().realpathed()
        val root = File(ws, "build").apply { mkdirs() }
        // Two read-only schemas that declare one root, with no config open.
        val one = write(ws, "cache/one.xdls", "root Lib {\n  lib {\n  }\n}\n")
        val two = write(ws, "cache/two.xdls", "root Lib {\n  lib {\n  }\n}\n")

        val fx = Fixture()
        fx.coordinator.commitManifests(
            "gradle", listOf(
                ContextManifest(
                    id = "build:x", displayName = ":x settings", kind = "buildScripts",
                    selectors = listOf(FileSelector.ConfigScripts(root.toPath())),
                    members = listOf(member(one, readOnly = true), member(two, readOnly = true)),
                ),
            )
        )
        fx.awaitIdle()

        fx.client.messages.any {
            it.type == MessageType.Warning && it.message.contains(":x settings")
        } shouldBe true
    }
})
