package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import xdl.eval.EffectiveDefinitionDumper
import xdl.lsp.manifest.KIND_PLUGIN_SOURCES
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.buildManifest
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf
import xdl.lsp.support.writeSchemaFiles

/**
 * The plugin descriptors of a universe where another package declares a root with the block name `plugin` too, a
 * shared block name (`docs/specs/root-block-names.md` §1.2). The server reads a descriptor by its role
 * ([DescriptorRole]), against the bootstrap `PluginDescriptor` whatever is written in its head
 * ([ReactionBinding.descriptorHost]). The spec checks three reads of the slots of a descriptor:
 *
 * - the live `<plugin-id>.xdl` of a plugin that a build applies;
 * - the presets of a sibling descriptor (`docs/specs/presets-spec.md` §15.1);
 * - the composition over a descriptor and the closure of the plugins it declares.
 */
class SharedPluginBlockNameSpec : FunSpec({

    /** The stand-in of the bootstrap schema, in the package of the bootstrap (see [writeSchemaFiles]). */
    val bootstrap = """
        root PluginDescriptor {
          plugin {
            defaults: [default]?
            presets: [String: default]?
            plugins: [String]?
          }
        }
    """.trimIndent() + "\n"

    /** A root of another package whose block name is `plugin`, so that a bare `plugin` head names two roots. */
    val sharer = "package dep\n\nroot X {\n  plugin {\n    x: Int?\n  }\n}\n"

    context("a consumer build whose universe shares the block name 'plugin'") {
        val schema = """
            root Settings {
              settings {
                defaults: [default]?
              }
            }
            root JavaLibrary {
              javaLib {
                name: String
                version: String?
              }
            }
        """.trimIndent() + "\n"

        val pluginId = "com.example.lib"
        val liveDescriptor =
            "plugin {\n  defaults [\n    javaLib { version \"live-ver\" }\n  ]\n" +
                "  presets [\n    fast: javaLib { version \"fast-ver\" }\n  ]\n}\n"

        /**
         * A build-scripts context over [schema], the bootstrap and [sharer], with an applied plugin whose live
         * descriptor is in a plugin-sources context of its own. The wire snapshot of the plugin writes another
         * version than the live descriptor, so that an assertion shows which of the two the evaluation read.
         */
        fun setup(): Pair<CoordinatorFixture, File> {
            val ws = tempdir().realpathed()
            val fx = CoordinatorFixture()
            val schemaFile = writeSchemaFiles(ws, schema, bootstrap)
            val sharerFile = File(ws, "schemas/dep.xdls").apply { writeText(sharer) }
            val schemasDir = File(ws, "build-logic/src/main/xdl").apply { mkdirs() }
            File(schemasDir, "$pluginId.xdl").writeText(liveDescriptor)
            val consumer = buildManifest(
                ws, schemaFile,
                listOf(PluginDefault(pluginId, "defaults [\n  javaLib { version \"wire-ver\" }\n]", emptyList())),
            )
            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    consumer.copy(members = consumer.members + MemberRef(uriOf(sharerFile), readOnly = false)),
                    ContextManifest(
                        id = "schemas:build-logic", displayName = "schemas:build-logic", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(schemasDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                ),
            )
            fx.awaitIdle()
            return fx to ws
        }

        test("the live descriptor's default still projects, with a ghost that navigates to it") {
            val (fx, ws) = setup()
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldContain
                "version: String = \"live-ver\" (plugin default for root javaLib)"

            fx.coordinator.setInlayHintClasses(setOf(InlayHintProvider.Class.Defaults))
            fx.coordinator.setInlayHintPreserveLocations(true)
            val targets = fx.coordinator.computeInlayHints(appUri)
                .flatMap { if (it.label.isRight) it.label.right else emptyList() }
                .mapNotNull { it.location?.uri }
                .mapNotNull { xdl.lsp.internal.Uris.toPath(it)?.toRealPath() }
            targets shouldContain File(ws, "build-logic/src/main/xdl/$pluginId.xdl").toPath().toRealPath()
        }

        test("the live descriptor's preset still resolves at a consumer's top level") {
            val (fx, ws) = setup()
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "fast {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            fx.client.latestDiagnostics(appUri) shouldBe emptyList()
            EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldContain
                "version: String = \"fast-ver\""
        }

        // A build script headed `plugin`, which has no descriptor role (see `DescriptorRole`).
        val ordinary = "plugin {\n  defaults [\n    javaLib { bogus 1 }\n  ]\n}\n"

        test("an ordinary config headed bare 'plugin' reports only the build's ambiguity") {
            val (fx, ws) = setup()
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, ordinary)
            fx.awaitIdle()

            val messages = fx.client.latestDiagnostics(appUri).map { Diagnostics.messageText(it) }
            messages.single() shouldContain "ambiguous block name 'plugin'"
        }

        test("an ordinary config headed bare 'plugin' has no defaults rule to find references from") {
            val (fx, ws) = setup()
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, ordinary)
            fx.awaitIdle()

            val headPos = offsetToPosition(ordinary, ordinary.indexOf("javaLib"))
            fx.coordinator.computeReferences(appUri, headPos, includeDeclaration = true) shouldBe emptyList()
            fx.coordinator.computePrepareRename(appUri, headPos) shouldBe null
        }
    }

    context("plugin authoring where the universe shares the block name 'plugin'") {
        val pluginSchema = """
            root JavaLibrary {
              javaLib {
                name: String
              }
            }
            extension Audit for JavaLibrary {
              audit {
                enabled: Bool = true
              }
            }
        """.trimIndent() + "\n"

        /** The sibling `q`, with a bare head as in a descriptor of a dependency's jar, and its only preset `shared`. */
        val qText = "plugin {\n  presets [\n    shared: audit { enabled true }\n  ]\n}\n"

        /**
         * One plugin-sources context whose source directory holds the descriptor `p` with the text [pText], its
         * sibling `q`, the plugin schema, the bootstrap stand-in and [sharer].
         */
        fun setup(pText: String): Triple<CoordinatorFixture, String, String> {
            val ws = tempdir().realpathed()
            val dir = File(ws, "proj/src/main/xdl").apply { mkdirs() }
            File(dir, "p.xdls").writeText(pluginSchema)
            File(dir, "bootstrap.xdls").writeText("package xdl.gradle.bootstrap\n\n$bootstrap")
            File(dir, "dep.xdls").writeText(sharer)
            val qXdl = File(dir, "q.xdl").apply { writeText(qText) }
            val pXdl = File(dir, "p.xdl")

            val fx = CoordinatorFixture()
            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    ContextManifest(
                        id = "plugin-sources:proj", displayName = "proj schemas", kind = KIND_PLUGIN_SOURCES,
                        selectors = listOf(FileSelector.SchemaSources(dir.toPath(), listOf("*.xdls", "*.xdl"))),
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

        test("a sibling's preset stays visible to the declare-it check") {
            val pText = "xdl.gradle.bootstrap.plugin {\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
            val (fx, pUri, _) = setup(pText)

            fx.client.latestDiagnostics(pUri).map { Diagnostics.messageText(it) } shouldContain
                "preset 'shared' is defined by plugin 'q', which this plugin does not declare; add it to plugins [ … ] to reference it"
        }

        test("a declared sibling's preset composes into the descriptor's resolution") {
            val pText = "xdl.gradle.bootstrap.plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
            val (fx, pUri, _) = setup(pText)

            fx.client.latestDiagnostics(pUri) shouldBe emptyList()
        }

        test("find-references from the bare-headed sibling's preset key reaches the referencing descriptor") {
            val pText = "xdl.gradle.bootstrap.plugin {\n  plugins [\"q\"]\n  presets [\n    mine: javaLib {\n      name \"app\"\n      shared {}\n    }\n  ]\n}\n"
            val (fx, pUri, qUri) = setup(pText)

            val keyPos = offsetToPosition(qText, qText.indexOf("shared"))
            val refs = fx.coordinator.computeReferences(qUri, keyPos, includeDeclaration = true)

            refs.any { it.uri == qUri && it.range.start == keyPos } shouldBe true
            refs.any { it.uri == pUri } shouldBe true
        }

        test("a bare-headed descriptor's own rules are still validated by the composition") {
            // The bare head is ambiguous here, so the document does not evaluate. The composition is then the only
            // reader of its preset, and the only source of the error.
            val pText = "plugin {\n  presets [\n    mine: javaLib {\n      bogus 1\n    }\n  ]\n}\n"
            val (fx, pUri, _) = setup(pText)

            fx.client.latestDiagnostics(pUri).map { Diagnostics.messageText(it) }.any { "bogus" in it } shouldBe true
        }
    }
})
