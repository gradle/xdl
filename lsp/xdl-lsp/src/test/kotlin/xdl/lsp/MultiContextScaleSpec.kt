package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import java.io.File

/**
 * The time of a manifest commit and of an edit of a schema that many contexts share, and the merge of the workspace
 * symbols of several contexts. The scale test builds 60 contexts that share 30 schemas and hold one schema of their
 * own each, so that each has its own fingerprint, then edits a shared schema.
 *
 * The bounds on the time are wide, so that the test fails on a cost that grows faster than linearly and not on the
 * speed of a machine. The test prints the times it measured.
 */
class MultiContextScaleSpec : FunSpec({

    fun uriOf(f: File): String = f.toPath().toUri().toString()
    fun write(ws: File, rel: String, text: String): File =
        File(ws, rel).apply { parentFile.mkdirs(); writeText(text) }

    fun schemaText(n: Int, pkg: String) = buildString {
        append("package $pkg\n\n")
        append("root T$n {\n  t$n {\n    version: Int\n    name: String\n  }\n}\n\n")
        append("record R$n {\n  size: Int\n  label: String\n}\n")
    }

    test("60-context shared-schema edit storm and workspace-symbol union stay sane") {
        val contextCount = 60
        val sharedSchemaCount = 30
        val ws = tempdir().realpathed()
        val shared = (0 until sharedSchemaCount).map { i -> write(ws, "lib/s$i.xdls", schemaText(i, "lib.p$i")) }
        val contexts = (0 until contextCount).map { c ->
            val unique = write(ws, "builds/b$c/own.xdls", schemaText(100 + c, "own.b$c"))
            val root = File(ws, "builds/b$c").apply { mkdirs() }
            ContextManifest(
                id = "build:$c", displayName = "build $c", kind = "buildScripts",
                selectors = listOf(FileSelector.ConfigScripts(root.toPath())),
                members = (shared + unique).map { MemberRef(uriOf(it), readOnly = false) },
            )
        }

        val pool = DocumentPool()
        val ctxSet = ContextSet(pool)
        val coordinator = Coordinator(DocumentStore(), pool, ctxSet, DiagnosticsPublisher { null })

        val commitStart = System.nanoTime()
        coordinator.commitManifests("gradle", contexts)
        check(coordinator.awaitIdle(30_000)) { "commit did not converge" }
        val commitMs = (System.nanoTime() - commitStart) / 1_000_000

        // Each context has a schema of its own, so the universes are distinct.
        ctxSet.all().size shouldBe contextCount + 1 // and the fallback context
        ctxSet.all().filterNot { it.isFallback }.map { it.universe }.distinct().size shouldBe contextCount

        // An edit of a shared schema changes every context, in one batch.
        shared[0].writeText(schemaText(0, "lib.p0") + "\nrecord Extra0 {\n  x: Int\n}\n")
        val stormStart = System.nanoTime()
        coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(shared[0]), FileChangeType.Changed)))
        check(coordinator.awaitIdle(30_000)) { "storm did not converge" }
        val stormMs = (System.nanoTime() - stormStart) / 1_000_000

        println("MultiContextScaleSpec: initial commit ($contextCount ctx x ${sharedSchemaCount + 1} schemas) = ${commitMs}ms, shared-edit storm = ${stormMs}ms")
        // The design gives each of the two times a budget of about 10 ms on the writer, far below these bounds.
        (commitMs < 2_000) shouldBe true
        (stormMs < 1_000) shouldBe true

        // The declarations of a shared schema appear once, whatever the number of contexts that hold it.
        val symbols = coordinator.computeWorkspaceSymbols("T0")
        symbols.count { it.name == "T0" } shouldBe 1

        // A root and a record per schema, and the record `Extra0` that the edit added.
        coordinator.computeWorkspaceSymbols("").size shouldBe (sharedSchemaCount + contextCount) * 2 + 1
        coordinator.shutdown()
    }

    test("workspace-symbol dedup prefers the writable representation") {
        val ws = tempdir().realpathed()
        val source = write(ws, "lib/src/main/xdl/lib.xdls", "root Lib {\n  lib {\n  }\n}\n")
        val extract = write(ws, "cache/lib.xdls", "root Lib {\n  lib {\n  }\n}\n")
        val libDir = File(ws, "lib/src/main/xdl")
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }

        val pool = DocumentPool()
        val ctxSet = ContextSet(pool)
        val coordinator = Coordinator(DocumentStore(), pool, ctxSet, DiagnosticsPublisher { null })
        coordinator.commitManifests(
            "gradle", listOf(
                ContextManifest(
                    id = "schemas:lib", displayName = "lib", kind = "schemaSources",
                    selectors = listOf(FileSelector.SchemaSources(libDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    members = listOf(MemberRef(uriOf(source), readOnly = false)),
                ),
                ContextManifest(
                    id = "build:consumer", displayName = "consumer", kind = "buildScripts",
                    selectors = listOf(FileSelector.ConfigScripts(consumerRoot.toPath())),
                    members = listOf(MemberRef(uriOf(extract), readOnly = true)),
                ),
            )
        )
        check(coordinator.awaitIdle()) { "did not converge" }

        val symbols = coordinator.computeWorkspaceSymbols("Lib")
        symbols.size shouldBeLessThan 3 // the root's declaration, once
        symbols.count { it.name == "Lib" } shouldBe 1
        symbols.single { it.name == "Lib" }.location.left.uri shouldBe uriOf(source)
        coordinator.shutdown()
    }

    test("workspace-symbol dedup prefers the Source-role entry over a WRITABLE Library twin (m12)") {
        val ws = tempdir().realpathed()
        val source = write(ws, "lib/src/main/xdl/lib.xdls", "root Lib {\n  lib {\n  }\n}\n")
        val twin = write(ws, "other/twin.xdls", "root Lib {\n  lib {\n  }\n}\n")
        val libDir = File(ws, "lib/src/main/xdl")
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }

        val pool = DocumentPool()
        val ctxSet = ContextSet(pool)
        val coordinator = Coordinator(DocumentStore(), pool, ctxSet, DiagnosticsPublisher { null })
        coordinator.commitManifests(
            "gradle", listOf(
                // The consuming context comes first, and both copies are writable, so only the role of the source
                // gives the copy that the symbols keep.
                ContextManifest(
                    id = "build:consumer", displayName = "consumer", kind = "buildScripts",
                    selectors = listOf(FileSelector.ConfigScripts(consumerRoot.toPath())),
                    members = listOf(MemberRef(uriOf(twin), readOnly = false)),
                ),
                ContextManifest(
                    id = "schemas:lib", displayName = "lib", kind = "schemaSources",
                    selectors = listOf(FileSelector.SchemaSources(libDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    members = listOf(MemberRef(uriOf(source), readOnly = false)),
                ),
            )
        )
        check(coordinator.awaitIdle()) { "did not converge" }

        val symbols = coordinator.computeWorkspaceSymbols("Lib")
        symbols.count { it.name == "Lib" } shouldBe 1
        symbols.single { it.name == "Lib" }.location.left.uri shouldBe uriOf(source)
        coordinator.shutdown()
    }
})
