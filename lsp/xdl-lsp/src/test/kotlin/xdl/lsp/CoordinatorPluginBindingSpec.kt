package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.io.File
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import xdl.lsp.manifest.KIND_PLUGIN_SOURCES
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf

/**
 * The plugin-authoring resolution of a plugin's own descriptor `<plugin-id>.xdl` (`docs/specs/presets-spec.md` §15),
 * which composes the document with the descriptors of the plugins it declares, transitively. The tests assert the
 * diagnostics, goto, completion and find-references of a reference to another plugin's preset. See
 * `pluginAuthoringResolutionFor` and `reachableSiblingDescriptors` in `Coordinator.kt`.
 *
 * The fixture of `setup` has two plugin-sources contexts, `p` and `q`. Each lists a schema of the other's directory as
 * a member, and the resolution then reads the descriptors of that directory. `q` defines the preset `shared`, and `p`,
 * the document under test, invokes it at an activation position of a rule body, as the example of §14 does.
 */
class CoordinatorPluginBindingSpec : FunSpec({

    /**
     * The plugins' schema. Its extension `audit` is the head of the referenced presets, since a rule body cannot
     * reference a root-headed preset (`docs/specs/presets-spec.md` §14).
     */
    val pluginSchema = """
        type ClassRef = Symbol
        root PluginDescriptor {
          plugin {
            defaults: [default]?
            presets: [String: default]?
            plugins: [String]?
            implementationClass: ClassRef?
            reactions: [ClassRef]?
          }
        }
        root JavaLibrary {
          javaLib {
            name: String
            tags: [String]?
          }
        }
        extension Audit for JavaLibrary {
          audit {
            enabled: Bool = true
            labels: [String]?
          }
        }
    """.trimIndent() + "\n"

    val qCleanText = "plugin {\n  presets [\n    shared: audit { enabled true }\n  ]\n}\n"

    /**
     * The fixture, the URI of `p.xdl` and the URI of `q.xdl`, in the two contexts of the class's doc comment.
     * `q.xdl` is on disk, where `reachableSiblingDescriptors` lists it, and open with [qText]. `p.xdl` is open with
     * [pText] only.
     */
    fun setup(pText: String, qText: String = qCleanText): Triple<CoordinatorFixture, String, String> {
        val ws = tempdir().realpathed()
        val pDir = File(ws, "p/src/main/xdl").apply { mkdirs() }
        val qDir = File(ws, "q/src/main/xdl").apply { mkdirs() }
        val pXdls = File(pDir, "p.xdls").apply { writeText(pluginSchema) }
        val qMarker = File(qDir, "q-marker.xdls").apply { writeText("") }
        val qXdl = File(qDir, "q.xdl").apply { writeText(qText) }
        val pXdl = File(pDir, "p.xdl")

        val fx = CoordinatorFixture()
        fx.coordinator.commitManifests(
            "gradle",
            listOf(
                ContextManifest(
                    id = "plugin-sources:p", displayName = "p schemas", kind = KIND_PLUGIN_SOURCES,
                    selectors = listOf(FileSelector.SchemaSources(pDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    members = listOf(MemberRef(uriOf(qMarker), readOnly = false)),
                ),
                ContextManifest(
                    id = "plugin-sources:q", displayName = "q schemas", kind = KIND_PLUGIN_SOURCES,
                    selectors = listOf(FileSelector.SchemaSources(qDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    members = listOf(MemberRef(uriOf(pXdls), readOnly = false)),
                ),
            ),
        )
        fx.awaitIdle()

        val pUri = uriOf(pXdl)
        val qUri = uriOf(qXdl)
        fx.open(qUri, qText)
        fx.open(pUri, pText)
        fx.awaitIdle()
        return Triple(fx, pUri, qUri)
    }

    test("multi-source overlay resolves a declared cross-plugin reference — diagnostics clean") {
        val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
        val (fx, pUri, qUri) = setup(pText)

        fx.client.latestDiagnostics(pUri) shouldBe emptyList()
        fx.client.latestDiagnostics(qUri) shouldBe emptyList()
        fx.coordinator.getEffectiveDefinition(pUri) shouldNotBe null
    }

    test("an undeclared cross-plugin reference publishes the codegen-parity visibility diagnostic") {
        // `p` does not declare `q`.
        val pText = "plugin {\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
        val (fx, pUri, _) = setup(pText)

        val diagnostics = fx.client.latestDiagnostics(pUri)
        diagnostics.map { Diagnostics.messageText(it) } shouldContain
            "preset 'shared' is defined by plugin 'q', which this plugin does not declare; add it to plugins [ … ] to reference it"
    }

    test("goto from the reference site resolves to q's own defining map-entry key") {
        val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
        val (fx, pUri, qUri) = setup(pText)

        val cursor = offsetToPosition(pText, pText.indexOf("shared {}") + 3)
        val location = fx.coordinator.computeDefinition(pUri, cursor)

        location shouldNotBe null
        location!!.uri shouldBe qUri
        val expectedKeyStart = offsetToPosition(qCleanText, qCleanText.indexOf("shared"))
        location.range.start shouldBe expectedKeyStart
    }

    test("completion inside p's own rule body offers q's preset by name") {
        val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib { name \"app\"  }\n  ]\n}\n"
        val (fx, pUri, _) = setup(pText)

        val cursor = offsetToPosition(pText, pText.indexOf("javaLib { name \"app\" ") + "javaLib { name \"app\" ".length)
        val items = fx.coordinator.computeCompletion(pUri, cursor)

        items.map { it.label } shouldContain "shared"
    }

    context("completion at a named rule's head") {
        // The head of a named rule may name a preset of the composed table (`docs/specs/presets-spec.md` §17.3). The
        // cursor is inside a written head, since a document with no head does not parse and composes nothing.

        test("head completion in p's own presets map offers a DECLARED sibling's preset") {
            val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: shared {}\n  ]\n}\n"
            val (fx, pUri, _) = setup(pText)

            val cursor = offsetToPosition(pText, pText.indexOf("mine: shared") + "mine: sha".length)
            val labels = fx.coordinator.computeCompletion(pUri, cursor).map { it.label }

            labels shouldContain "shared"
            // A head that the schema declares.
            labels shouldContain "javaLib"
            // The name that the rule defines, whose refinement would be a cycle (`docs/specs/presets-spec.md` §17.3).
            labels shouldNotContain "mine"
        }

        test("head completion never offers an UNDECLARED sibling's preset (§15.1)") {
            val pText = "plugin {\n  presets [\n    mine: shared {}\n  ]\n}\n"
            val (fx, pUri, _) = setup(pText)

            val cursor = offsetToPosition(pText, pText.indexOf("mine: shared") + "mine: sha".length)
            val labels = fx.coordinator.computeCompletion(pUri, cursor).map { it.label }

            labels shouldNotContain "shared"
            labels shouldContain "javaLib"
        }
    }

    test("completion inside plugins [ … ] offers q's id, never p's own") {
        val pText = "plugin {\n  plugins [ ]\n}\n"
        val (fx, pUri, _) = setup(pText)

        val cursor = offsetToPosition(pText, pText.indexOf("[ ") + 2)
        val items = fx.coordinator.computeCompletion(pUri, cursor)

        items.map { it.label } shouldContain "q"
        items.map { it.label } shouldNotContain "p"
    }

    test("a container-only preset body composes cleanly across the plugin boundary") {
        // The body of `tagged` writes only a container op, which leaves no `Provenance.Preset` on a property.
        val qContainerText = "plugin {\n  presets [\n    tagged: audit { labels { append [\"from-q\"] } }\n  ]\n}\n"
        val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      tagged {}\n    }\n  ]\n}\n"
        val (fx, pUri, qUri) = setup(pText, qContainerText)

        fx.client.latestDiagnostics(pUri) shouldBe emptyList()
        fx.client.latestDiagnostics(qUri) shouldBe emptyList()
    }

    context("find-references from a dependency to its dependents") {
        // Find-references from the defining key in `q` reaches the reference in `p`, the reverse of goto.

        test("find-references from q's defining key includes p's reference site") {
            val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
            val (fx, pUri, qUri) = setup(pText)

            val keyPos = offsetToPosition(qCleanText, qCleanText.indexOf("shared"))
            val refs = fx.coordinator.computeReferences(qUri, keyPos, includeDeclaration = true)

            refs.any { it.uri == qUri && it.range.start == keyPos } shouldBe true
            refs.any { it.uri == pUri } shouldBe true
        }

        test("both initiation directions — q's key and p's reference site — return the same reference set") {
            val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
            val (fx, pUri, qUri) = setup(pText)

            val keyPos = offsetToPosition(qCleanText, qCleanText.indexOf("shared"))
            val fromKey = fx.coordinator.computeReferences(qUri, keyPos, includeDeclaration = true)

            val sitePos = offsetToPosition(pText, pText.indexOf("shared {}") + 1)
            val fromSite = fx.coordinator.computeReferences(pUri, sitePos, includeDeclaration = true)

            fromKey.map { it.uri to it.range }.toSet() shouldBe fromSite.map { it.uri to it.range }.toSet()
        }

        test("an undeclared referencing descriptor's site is not included in q's references") {
            // `p` does not declare `q`, which makes the reference an error (`docs/specs/presets-spec.md` §15.1).
            val pText = "plugin {\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
            val (fx, pUri, qUri) = setup(pText)

            val keyPos = offsetToPosition(qCleanText, qCleanText.indexOf("shared"))
            val refs = fx.coordinator.computeReferences(qUri, keyPos, includeDeclaration = true)

            refs.any { it.uri == pUri } shouldBe false
        }

        test("a container-only preset body's reference site is still found") {
            // The body of `tagged` writes only a container op; see `AstWalk.collectPresetInvocationSites`.
            val qContainerText = "plugin {\n  presets [\n    tagged: audit { labels { append [\"from-q\"] } }\n  ]\n}\n"
            val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      tagged {}\n    }\n  ]\n}\n"
            val (fx, pUri, qUri) = setup(pText, qContainerText)

            val keyPos = offsetToPosition(qContainerText, qContainerText.indexOf("tagged"))
            val refs = fx.coordinator.computeReferences(qUri, keyPos, includeDeclaration = true)

            refs.any { it.uri == pUri } shouldBe true
        }
    }

    context("sibling-scan memoization") {
        // An edit to `q`, in its open buffer or on disk, composes `p` again, though the scan of the sibling descriptors
        // is memoized (`reachableSiblingDescriptors` in `Coordinator.kt`).

        test("editing q's OPEN buffer recomposes p — no stale sibling-scan cache") {
            val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
            val (fx, pUri, qUri) = setup(pText)
            fx.client.latestDiagnostics(pUri) shouldBe emptyList()

            // `q` renames `shared`, which leaves the reference in `p` resolving to nothing.
            val qEdited = "plugin {\n  presets [\n    renamed: audit { enabled true }\n  ]\n}\n"
            fx.change(qUri, qEdited, version = 2)
            fx.awaitIdle()

            fx.client.latestDiagnostics(pUri).shouldNotBeEmpty()
        }

        test("a disk-only edit to q, delivered via watched-file event, updates p's diagnostics — no stale sibling-scan cache") {
            val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
            val ws = tempdir().realpathed()
            val pDir = File(ws, "p/src/main/xdl").apply { mkdirs() }
            val qDir = File(ws, "q/src/main/xdl").apply { mkdirs() }
            val pXdls = File(pDir, "p.xdls").apply { writeText(pluginSchema) }
            val qMarker = File(qDir, "q-marker.xdls").apply { writeText("") }
            val qFile = File(qDir, "q.xdl").apply { writeText(qCleanText) } // never opened
            val pXdlFile = File(pDir, "p.xdl")

            val fx = CoordinatorFixture()
            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    ContextManifest(
                        id = "plugin-sources:p", displayName = "p schemas", kind = KIND_PLUGIN_SOURCES,
                        selectors = listOf(FileSelector.SchemaSources(pDir.toPath(), listOf("*.xdls", "*.xdl"))),
                        members = listOf(MemberRef(uriOf(qMarker), readOnly = false)),
                    ),
                    ContextManifest(
                        id = "plugin-sources:q", displayName = "q schemas", kind = KIND_PLUGIN_SOURCES,
                        selectors = listOf(FileSelector.SchemaSources(qDir.toPath(), listOf("*.xdls", "*.xdl"))),
                        // As in `setup`, this member puts `p.xdls` in the pool, from which `p`'s selector takes it
                        // (`ContextSet.membersOf`).
                        members = listOf(MemberRef(uriOf(pXdls), readOnly = false)),
                    ),
                ),
            )
            fx.awaitIdle()

            val pUri = uriOf(pXdlFile)
            val qUri = uriOf(qFile)
            fx.open(pUri, pText)
            fx.awaitIdle()
            fx.client.latestDiagnostics(pUri) shouldBe emptyList()

            // The edit on disk keeps the modification time of the file, as two writes within one tick of a coarse
            // file system do. The test then asserts that the watched-file event, and not the time, invalidates the
            // memo.
            val originalMtime = java.nio.file.Files.getLastModifiedTime(qFile.toPath())
            qFile.writeText("plugin {\n  presets [\n    renamed: audit { enabled true }\n  ]\n}\n")
            java.nio.file.Files.setLastModifiedTime(qFile.toPath(), originalMtime)
            fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(qUri, FileChangeType.Changed)))
            fx.awaitIdle()

            fx.client.latestDiagnostics(pUri).shouldNotBeEmpty()
        }
    }

    context("a binary dependency's materialized descriptor") {
        // The descriptor of a binary dependency, which the manifest lists as a `DescriptorRef` (see
        // `DocClass.DerivedDescriptor`). The resolution reads it as it reads the descriptor of a sibling directory.

        val rCleanText = "plugin {\n  presets [\n    sharedBinary: audit { enabled true }\n  ]\n}\n"

        /**
         * The fixture, the URI of `p.xdl` and the URI of the descriptor of `r`, a binary dependency of the only
         * context, `p`. The descriptor is a file under `.gradle/xdl/derived/`, as the producer of the manifest writes
         * it, with [rText]. `p.xdl` is open with [pText].
         */
        fun setupBinaryDependency(pText: String, rText: String = rCleanText): Triple<CoordinatorFixture, String, String> {
            val ws = tempdir().realpathed()
            val pDir = File(ws, "p/src/main/xdl").apply { mkdirs() }
            val pXdls = File(pDir, "p.xdls").apply { writeText(pluginSchema) }
            val pXdl = File(pDir, "p.xdl")
            val rDescriptorFile = File(ws, ".gradle/xdl/derived/r.jar_META-INF_xdl_r.xdl")
                .apply { parentFile.mkdirs(); writeText(rText) }

            val fx = CoordinatorFixture()
            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    ContextManifest(
                        id = "plugin-sources:p", displayName = "p schemas", kind = KIND_PLUGIN_SOURCES,
                        selectors = listOf(FileSelector.SchemaSources(pDir.toPath(), listOf("*.xdls", "*.xdl"))),
                        // No other context puts `p.xdls` in the pool, so `p` lists it as a member.
                        members = listOf(MemberRef(uriOf(pXdls), readOnly = false)),
                        descriptorMembers = listOf(DescriptorRef(pluginId = "r", uri = uriOf(rDescriptorFile))),
                    ),
                ),
            )
            fx.awaitIdle()

            // No selector claims the descriptor, so a hover in it reads the fallback universe. An unclaimed copy of
            // the schema, outside `p`'s directory, fills that universe.
            fx.openSchema(uriOf(File(ws, "loose/s.xdls")), pluginSchema)
            fx.awaitIdle()

            val pUri = uriOf(pXdl)
            fx.open(pUri, pText)
            fx.awaitIdle()
            return Triple(fx, pUri, uriOf(rDescriptorFile))
        }

        test("R1: a declared reference into a BINARY dependency's materialized descriptor resolves — diagnostics clean") {
            val pText = "plugin {\n  plugins [\"r\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      sharedBinary {}\n    }\n  ]\n}\n"
            val (fx, pUri, _) = setupBinaryDependency(pText)

            fx.client.latestDiagnostics(pUri) shouldBe emptyList()
            fx.coordinator.getEffectiveDefinition(pUri) shouldNotBe null
        }

        test("R1: an undeclared reference into a binary dependency still publishes the visibility diagnostic") {
            val pText = "plugin {\n  presets [\n    mine: javaLib {\n      name \"app\"\n      sharedBinary {}\n    }\n  ]\n}\n"
            val (fx, pUri, _) = setupBinaryDependency(pText)

            val diagnostics = fx.client.latestDiagnostics(pUri)
            diagnostics.map { Diagnostics.messageText(it) } shouldContain
                "preset 'sharedBinary' is defined by plugin 'r', which this plugin does not declare; add it to plugins [ … ] to reference it"
        }

        test("R1: goto from the reference site lands in r's materialized descriptor file") {
            val pText = "plugin {\n  plugins [\"r\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      sharedBinary {}\n    }\n  ]\n}\n"
            val (fx, pUri, rUri) = setupBinaryDependency(pText)

            val cursor = offsetToPosition(pText, pText.indexOf("sharedBinary {}") + 3)
            val location = fx.coordinator.computeDefinition(pUri, cursor)

            location shouldNotBe null
            location!!.uri shouldBe rUri
            val expectedKeyStart = offsetToPosition(rCleanText, rCleanText.indexOf("sharedBinary"))
            location.range.start shouldBe expectedKeyStart
        }

        test("R1: completion inside p's own rule body offers r's binary-dependency preset by name") {
            val pText = "plugin {\n  plugins [\"r\"]\n  presets [\n    mine: javaLib { name \"app\"  }\n  ]\n}\n"
            val (fx, pUri, _) = setupBinaryDependency(pText)

            val cursor = offsetToPosition(pText, pText.indexOf("javaLib { name \"app\" ") + "javaLib { name \"app\" ".length)
            val items = fx.coordinator.computeCompletion(pUri, cursor)

            items.map { it.label } shouldContain "sharedBinary"
        }

        test("R1: completion inside plugins [ … ] offers r's id (the binary dependency)") {
            val pText = "plugin {\n  plugins [ ]\n}\n"
            val (fx, pUri, _) = setupBinaryDependency(pText)

            val cursor = offsetToPosition(pText, pText.indexOf("[ ") + 2)
            val items = fx.coordinator.computeCompletion(pUri, cursor)

            items.map { it.label } shouldContain "r"
        }

        test("R1: a descriptor re-advertised under a new plugin id is not served the pre-commit resolution") {
            // The second commit changes only the `DescriptorRef.pluginId` of the same file. Every file fact of the
            // memo's fingerprint and the universe stay the same. The test checks the generation of the context in that
            // fingerprint (`pluginAuthoringResolutionFor` in `Coordinator.kt`).
            val ws = tempdir().realpathed()
            val pDir = File(ws, "p/src/main/xdl").apply { mkdirs() }
            val pXdls = File(pDir, "p.xdls").apply { writeText(pluginSchema) }
            val pXdl = File(pDir, "p.xdl")
            val rDescriptorFile = File(ws, ".gradle/xdl/derived/r.jar_META-INF_xdl_r.xdl")
                .apply { parentFile.mkdirs(); writeText(rCleanText) }

            fun manifestFor(pluginId: String) = ContextManifest(
                id = "plugin-sources:p", displayName = "p schemas", kind = KIND_PLUGIN_SOURCES,
                selectors = listOf(FileSelector.SchemaSources(pDir.toPath(), listOf("*.xdls", "*.xdl"))),
                members = listOf(MemberRef(uriOf(pXdls), readOnly = false)),
                descriptorMembers = listOf(DescriptorRef(pluginId = pluginId, uri = uriOf(rDescriptorFile))),
            )

            val fx = CoordinatorFixture()
            fx.coordinator.commitManifests("gradle", listOf(manifestFor("r")))
            fx.awaitIdle()
            // The unclaimed copy of the schema, as in `setupBinaryDependency`.
            fx.openSchema(uriOf(File(ws, "loose/s.xdls")), pluginSchema)
            fx.awaitIdle()

            val pUri = uriOf(pXdl)
            val pText = "plugin {\n  plugins [\"r\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      sharedBinary {}\n    }\n  ]\n}\n"
            fx.open(pUri, pText)
            fx.awaitIdle()
            fx.client.latestDiagnostics(pUri) shouldBe emptyList()

            fx.coordinator.commitManifests("gradle", listOf(manifestFor("s")))
            fx.awaitIdle()

            // The manifest now lists the descriptor under `s`, which `p` does not declare
            // (`docs/specs/presets-spec.md` §15.1).
            fx.client.latestDiagnostics(pUri).map { Diagnostics.messageText(it) } shouldContain
                "preset 'sharedBinary' is defined by plugin 's', which this plugin does not declare; add it to plugins [ … ] to reference it"
        }

        test("R1: the materialized descriptor is read-only/non-evaluable but still hoverable once opened") {
            val pText = "plugin {\n  plugins [\"r\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      sharedBinary {}\n    }\n  ]\n}\n"
            val (fx, pUri, rUri) = setupBinaryDependency(pText)
            // Goto resolves the location from the text on disk, before the descriptor is open.
            val cursor = offsetToPosition(pText, pText.indexOf("sharedBinary {}") + 3)
            val location = fx.coordinator.computeDefinition(pUri, cursor)!!
            location.uri shouldBe rUri

            // A client opens the target of the goto; see `DocClass.DerivedDescriptor`.
            fx.open(rUri, rCleanText)
            fx.awaitIdle()
            fx.client.latestDiagnostics(rUri) shouldBe emptyList()

            // The cursor is on the top-level head, which the hover resolves with no evaluated tree. A hover on the
            // key `sharedBinary` would resolve nothing, since the preset table of a document of the fallback context
            // is empty.
            val pluginPos = offsetToPosition(rCleanText, rCleanText.indexOf("plugin"))
            val hover = fx.coordinator.computeHover(rUri, pluginPos)
            hover shouldNotBe null
        }
    }

    context("several descriptors in one project") {
        // A project ships several descriptors from one directory (`docs/specs/presets-spec.md` §15.1), and the
        // resolution reads the document's own directory first (`reachableSiblingDescriptors` in `Coordinator.kt`).

        /** The fixture of `setup`, with `p.xdl` and `q.xdl` in the directory of one plugin-sources context. */
        fun setupSameProject(pText: String, qText: String = qCleanText): Triple<CoordinatorFixture, String, String> {
            val ws = tempdir().realpathed()
            val dir = File(ws, "proj/src/main/xdl").apply { mkdirs() }
            val pXdls = File(dir, "p.xdls").apply { writeText(pluginSchema) }
            val qXdl = File(dir, "q.xdl").apply { writeText(qText) }
            val pXdl = File(dir, "p.xdl")

            val fx = CoordinatorFixture()
            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    ContextManifest(
                        id = "plugin-sources:proj", displayName = "proj schemas", kind = KIND_PLUGIN_SOURCES,
                        selectors = listOf(FileSelector.SchemaSources(dir.toPath(), listOf("*.xdls", "*.xdl"))),
                        members = listOf(MemberRef(uriOf(pXdls), readOnly = false)),
                    ),
                ),
            )
            fx.awaitIdle()

            val pUri = uriOf(pXdl)
            val qUri = uriOf(qXdl)
            fx.open(qUri, qText)
            fx.open(pUri, pText)
            fx.awaitIdle()
            return Triple(fx, pUri, qUri)
        }

        test("HEADLINE: p declares a same-directory sibling q and references its preset — diagnostics clean") {
            val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
            val (fx, pUri, qUri) = setupSameProject(pText)

            fx.client.latestDiagnostics(pUri) shouldBe emptyList()
            fx.client.latestDiagnostics(qUri) shouldBe emptyList()
            fx.coordinator.getEffectiveDefinition(pUri) shouldNotBe null
        }

        test("an undeclared same-directory reference publishes the declare-it diagnostic naming q") {
            val pText = "plugin {\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
            val (fx, pUri, _) = setupSameProject(pText)

            val diagnostics = fx.client.latestDiagnostics(pUri)
            diagnostics.map { Diagnostics.messageText(it) } shouldContain
                "preset 'shared' is defined by plugin 'q', which this plugin does not declare; add it to plugins [ … ] to reference it"
        }

        test("goto from p's reference resolves to q's own defining map-entry key, same context") {
            val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
            val (fx, pUri, qUri) = setupSameProject(pText)

            val cursor = offsetToPosition(pText, pText.indexOf("shared {}") + 3)
            val location = fx.coordinator.computeDefinition(pUri, cursor)

            location shouldNotBe null
            location!!.uri shouldBe qUri
            val expectedKeyStart = offsetToPosition(qCleanText, qCleanText.indexOf("shared"))
            location.range.start shouldBe expectedKeyStart
        }

        test("completion inside p's own rule body offers same-directory q's preset by name") {
            val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib { name \"app\"  }\n  ]\n}\n"
            val (fx, pUri, _) = setupSameProject(pText)

            val cursor = offsetToPosition(pText, pText.indexOf("javaLib { name \"app\" ") + "javaLib { name \"app\" ".length)
            val items = fx.coordinator.computeCompletion(pUri, cursor)

            items.map { it.label } shouldContain "shared"
        }

        test("completion inside plugins [ … ] offers same-directory q's id, never p's own") {
            val pText = "plugin {\n  plugins [ ]\n}\n"
            val (fx, pUri, _) = setupSameProject(pText)

            val cursor = offsetToPosition(pText, pText.indexOf("[ ") + 2)
            val items = fx.coordinator.computeCompletion(pUri, cursor)

            items.map { it.label } shouldContain "q"
            items.map { it.label } shouldNotContain "p"
        }

        test("editing same-directory q's OPEN buffer recomposes open p — fan-out reaches same-context siblings") {
            val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
            val (fx, pUri, qUri) = setupSameProject(pText)
            fx.client.latestDiagnostics(pUri) shouldBe emptyList()

            // `q` renames `shared`, which leaves the reference in `p` resolving to nothing.
            val qEdited = "plugin {\n  presets [\n    renamed: audit { enabled true }\n  ]\n}\n"
            fx.change(qUri, qEdited, version = 2)
            fx.awaitIdle()

            fx.client.latestDiagnostics(pUri).shouldNotBeEmpty()
        }

        test("find-references from same-directory q's defining key includes p's reference site") {
            val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
            val (fx, pUri, qUri) = setupSameProject(pText)

            val keyPos = offsetToPosition(qCleanText, qCleanText.indexOf("shared"))
            val refs = fx.coordinator.computeReferences(qUri, keyPos, includeDeclaration = true)

            refs.any { it.uri == qUri && it.range.start == keyPos } shouldBe true
            refs.any { it.uri == pUri } shouldBe true
        }

        test("collision: a same-directory sibling wins over a same-id library-directory sibling") {
            val ws = tempdir().realpathed()
            val ownDir = File(ws, "proj/src/main/xdl").apply { mkdirs() }
            val libDir = File(ws, "libq/src/main/xdl").apply { mkdirs() }

            val ownXdls = File(ownDir, "p.xdls").apply { writeText(pluginSchema) }
            // Only the `q` of the document's directory defines `sameDirOnly`.
            val sameDirQText = "plugin {\n  presets [\n    shared: audit { enabled true }\n" +
                "    sameDirOnly: audit { enabled true }\n  ]\n}\n"
            File(ownDir, "q.xdl").apply { writeText(sameDirQText) }
            val pXdlFile = File(ownDir, "p.xdl")

            val libMarker = File(libDir, "q-marker.xdls").apply { writeText("") }
            // Only the `q` of the member's directory defines `libOnly`.
            val libQText = "plugin {\n  presets [\n    shared: audit { enabled false }\n" +
                "    libOnly: audit { enabled true }\n  ]\n}\n"
            File(libDir, "q.xdl").apply { writeText(libQText) }

            val fx = CoordinatorFixture()
            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    ContextManifest(
                        id = "plugin-sources:proj", displayName = "proj schemas", kind = KIND_PLUGIN_SOURCES,
                        selectors = listOf(FileSelector.SchemaSources(ownDir.toPath(), listOf("*.xdls", "*.xdl"))),
                        members = listOf(
                            MemberRef(uriOf(ownXdls), readOnly = false),
                            MemberRef(uriOf(libMarker), readOnly = false),
                        ),
                    ),
                ),
            )
            fx.awaitIdle()

            val pUri = uriOf(pXdlFile)
            val pText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      sameDirOnly {}\n    }\n  ]\n}\n"
            fx.open(pUri, pText)
            fx.awaitIdle()

            fx.client.latestDiagnostics(pUri) shouldBe emptyList()

            // No reachable descriptor defines `libOnly`, so its error is not the visibility error.
            val libOnlyText = "plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      libOnly {}\n    }\n  ]\n}\n"
            fx.change(pUri, libOnlyText, version = 2)
            fx.awaitIdle()
            fx.client.latestDiagnostics(pUri).map { Diagnostics.messageText(it) }.none {
                it.contains("libOnly") && it.contains("add it to plugins")
            } shouldBe true
        }
    }

    context("ClassRef legality") {
        // The diagnostic of a `ClassRef` that is not a Java class name; see `PluginAuthoring.classRefProblems`.

        test("an unspellable reactions ClassRef publishes a located diagnostic at the symbol") {
            val pText = "plugin {\n  reactions [:my-plugin.Foo]\n}\n"
            val (fx, pUri, _) = setup(pText)

            val diagnostics = fx.client.latestDiagnostics(pUri)
            diagnostics.map { Diagnostics.messageText(it) } shouldContain
                "class reference ':my-plugin.Foo' is not a valid Java class name: " +
                "segment 'my-plugin' is not a Java identifier; a ClassRef is a class's " +
                "fully-qualified name as written in Java source"
            val diagnostic = diagnostics.first { Diagnostics.messageText(it).startsWith("class reference") }
            diagnostic.range.start shouldBe offsetToPosition(pText, pText.indexOf(":my-plugin.Foo"))
            diagnostic.range.end shouldBe offsetToPosition(pText, pText.indexOf("]\n}"))
        }

        test("a keyword-segmented implementationClass publishes the same diagnostic") {
            val pText = "plugin {\n  implementationClass :for.Foo\n}\n"
            val (fx, pUri, _) = setup(pText)

            fx.client.latestDiagnostics(pUri).map { Diagnostics.messageText(it) } shouldContain
                "class reference ':for.Foo' is not a valid Java class name: " +
                "segment 'for' is a reserved Java name; a ClassRef is a class's " +
                "fully-qualified name as written in Java source"
        }

        test("legal class references — nested source spellings included — publish nothing") {
            val pText = "plugin {\n  implementationClass :com.example.FooPlugin\n" +
                "  reactions [:com.example.FooReaction, :com.example.Outer.Inner]\n}\n"
            val (fx, pUri, _) = setup(pText)

            fx.client.latestDiagnostics(pUri) shouldBe emptyList()
        }
    }

})
