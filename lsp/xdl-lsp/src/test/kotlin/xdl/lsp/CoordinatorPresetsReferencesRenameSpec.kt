package xdl.lsp

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf
import java.io.File

/**
 * Find-references and rename of a named preset (`docs/specs/presets-spec.md` §10), from its defining key and from
 * an invocation at each of the three positions of §6.2. The schema has a root, a record and an extension, a head of
 * each kind.
 */
class CoordinatorPresetsReferencesRenameSpec : FunSpec({

    val schema = """
        trait Jvmable { placeholder: Bool? }
        extension Audit for Jvmable {
          audit {
            level: Int = 1
          }
        }
        record Jvm {
          memory: Int = 512
        }
        root Settings {
          settings {
            defaults: [default]?
            presets: [String: default]?
          }
        }
        root JavaLibrary {
          javaLib {
            javaVersion: Int = 11
            debug: Bool = true
            dependencies: Dependencies?
          }
        }
        record Dependencies {
          api: [String]
        }
        root ContainerLib {
          containerLib {
            deps: [String]
          }
        }
        root PythonLibrary {
          pyLib {
            pyVersion: String = "3.11"
          }
        }
        root Project with Jvmable {
          project {
            jvm: Jvm?
          }
        }
    """.trimIndent() + "\n"

    /** The stand-in of the Gradle bootstrap schema; see [xdl.lsp.support.writeSchemaFiles]. */
    val bootstrap = """
        root PluginDescriptor {
          plugin {
            defaults: [default]?
            presets: [String: default]?
          }
        }
    """.trimIndent() + "\n"

    fun fixtureWithSchema() = fixtureWithSchema(schema, bootstrap = bootstrap)
    fun fixtureWithPlugins(vararg pluginDefaults: PluginDefault) = fixtureWithSchema(schema, pluginDefaults.toList(), bootstrap = bootstrap)

    fun keyPositionIn(text: String, name: String): Position = offsetToPosition(text, text.indexOf("$name:"))

    context("find-references") {
        test("references from an invocation head return the defining key plus every invocation") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val app1Uri = uriOf(File(ws, "app1.gradle.xdl"))
            val app2Uri = uriOf(File(ws, "app2.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.open(app1Uri, "java17Lib {}\n")
            fx.open(app2Uri, "java17Lib {}\n")
            fx.awaitIdle()

            val refs = fx.coordinator.computeReferences(app1Uri, Position(0, 3), includeDeclaration = true)

            val keyPos = keyPositionIn(settingsText, "java17Lib")
            refs.any { it.uri == settingsUri && it.range.start == keyPos } shouldBe true
            refs.any { it.uri == app1Uri } shouldBe true
            refs.any { it.uri == app2Uri } shouldBe true
        }

        test("references from the defining map-entry key return the same complete set") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val app1Uri = uriOf(File(ws, "app1.gradle.xdl"))
            val app2Uri = uriOf(File(ws, "app2.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.open(app1Uri, "java17Lib {}\n")
            fx.open(app2Uri, "java17Lib {}\n")
            fx.awaitIdle()

            val keyPos = keyPositionIn(settingsText, "java17Lib")
            val refs = fx.coordinator.computeReferences(settingsUri, keyPos, includeDeclaration = true)

            refs.any { it.uri == settingsUri && it.range.start == keyPos } shouldBe true
            refs.any { it.uri == app1Uri } shouldBe true
            refs.any { it.uri == app2Uri } shouldBe true
        }

        test("references include a record-headed preset invocation at value position") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n    bigMem: Jvm { memory 4096 }\n  ]\n}\n"
            fx.open(settingsUri, settingsText)
            val appText = "project {\n  jvm bigMem {}\n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("bigMem") + 1)
            val refs = fx.coordinator.computeReferences(appUri, cursor, includeDeclaration = true)

            val keyPos = keyPositionIn(settingsText, "bigMem")
            refs.any { it.uri == settingsUri && it.range.start == keyPos } shouldBe true
            refs.any { it.uri == appUri } shouldBe true
        }

        test("references include an extension-headed preset invocation at activation position") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n    auditPack: Audit { level 5 }\n  ]\n}\n"
            fx.open(settingsUri, settingsText)
            val appText = "project {\n  auditPack {}\n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("auditPack") + 1)
            val refs = fx.coordinator.computeReferences(appUri, cursor, includeDeclaration = true)

            val keyPos = keyPositionIn(settingsText, "auditPack")
            refs.any { it.uri == settingsUri && it.range.start == keyPos } shouldBe true
            refs.any { it.uri == appUri } shouldBe true
        }

        test("references on a whole-poisoned preset still find both conflicting definition sites") {
            val (fx, ws) = fixtureWithPlugins(
                PluginDefault("com.example.a", "presets [\n  toolLib: javaLib { javaVersion 17 }\n]", emptyList()),
                PluginDefault("com.example.b", "presets [\n  toolLib: pyLib { pyVersion \"3.9\" }\n]", emptyList()),
            )
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "toolLib {}\n")
            fx.awaitIdle()

            val refs = fx.coordinator.computeReferences(appUri, Position(0, 3), includeDeclaration = true)

            // The definition site in each plugin, though the composition poisons the name (`docs/specs/presets-spec.md`
            // §5.1).
            val locs = refs.filter { it.uri.contains("com.example") }
            locs.size shouldBe 2
            // The invocation of the poisoned name, which projects no node; see `AstWalk.collectPresetInvocationSites`.
            refs.any { it.uri == appUri } shouldBe true
        }
    }

    context("a preset body that only contributes container ops") {
        // The invocation of such a preset leaves no `Provenance.Preset` on a property; see
        // `AstWalk.collectPresetInvocationSites`.

        test("references from the nested use site of a container-ops-only RECORD preset find the defining key and the invocation") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n" +
                "    settingsDeps: Dependencies { api { append [\"settings\"] } }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, settingsText)
            val appText = "javaLib {\n  dependencies settingsDeps {}\n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("settingsDeps") + 1)
            val refs = fx.coordinator.computeReferences(appUri, cursor, includeDeclaration = true)

            val keyPos = keyPositionIn(settingsText, "settingsDeps")
            refs.any { it.uri == settingsUri && it.range.start == keyPos } shouldBe true
            refs.any { it.uri == appUri } shouldBe true
        }

        test("rename of a container-ops-only RECORD preset from its nested use site updates the defining key and the invocation") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n" +
                "    settingsDeps: Dependencies { api { append [\"settings\"] } }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, settingsText)
            val appText = "javaLib {\n  dependencies settingsDeps {}\n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("settingsDeps") + 1)
            val edit = fx.coordinator.computeRename(appUri, cursor, "corpDeps").get()

            edit.changes[settingsUri].orEmpty().any { it.newText == "corpDeps" } shouldBe true
            edit.changes[appUri].orEmpty().any { it.newText == "corpDeps" } shouldBe true
        }

        test("rename of a container-ops-only ROOT preset from its top-level use site updates the defining key and the invocation") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n" +
                "    coreDeps: containerLib { deps { append [\"core\"] } }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.open(appUri, "coreDeps {}\n")
            fx.awaitIdle()

            val refs = fx.coordinator.computeReferences(appUri, Position(0, 3), includeDeclaration = true)
            val keyPos = keyPositionIn(settingsText, "coreDeps")
            refs.any { it.uri == settingsUri && it.range.start == keyPos } shouldBe true
            refs.any { it.uri == appUri } shouldBe true

            val edit = fx.coordinator.computeRename(appUri, Position(0, 3), "corpDeps").get()
            edit.changes[settingsUri].orEmpty().any { it.newText == "corpDeps" } shouldBe true
            edit.changes[appUri].orEmpty().any { it.newText == "corpDeps" } shouldBe true
        }
    }

    context("rename") {
        test("rename from an invocation head updates the defining key and every invocation") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.open(appUri, "java17Lib {}\n")
            fx.awaitIdle()

            val edit = fx.coordinator.computeRename(appUri, Position(0, 3), "corp17Lib").get()

            val settingsEdits = edit.changes[settingsUri].orEmpty()
            settingsEdits.any { it.newText == "corp17Lib" } shouldBe true
            val appEdits = edit.changes[appUri].orEmpty()
            appEdits.any { it.newText == "corp17Lib" } shouldBe true
        }

        test("rename from the defining map-entry key produces the same edit set") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.open(appUri, "java17Lib {}\n")
            fx.awaitIdle()

            val keyPos = keyPositionIn(settingsText, "java17Lib")
            val edit = fx.coordinator.computeRename(settingsUri, keyPos, "corp17Lib").get()

            edit.changes[settingsUri].orEmpty().any { it.newText == "corp17Lib" } shouldBe true
            edit.changes[appUri].orEmpty().any { it.newText == "corp17Lib" } shouldBe true
        }

        test("prepareRename on an invocation head reports the preset's current name") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n")
            fx.open(appUri, "java17Lib {}\n")
            fx.awaitIdle()

            val info = fx.coordinator.computePrepareRename(appUri, Position(0, 3))
            info?.currentName shouldBe "java17Lib"
        }

        test("rename refuses when the new name would be shadowed by a schema entity") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n")
            fx.open(appUri, "java17Lib {}\n")
            fx.awaitIdle()

            val thrown = shouldThrow<ResponseErrorException> {
                fx.coordinator.computeRename(appUri, Position(0, 3), "javaLib")
            }
            thrown.responseError.message.contains("shadowed") shouldBe true
        }

        test("rename refuses when the new name collides with another live preset") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(
                settingsUri,
                "settings {\n  presets [\n" +
                    "    java17Lib: javaLib { javaVersion 17 }\n" +
                    "    java21Lib: javaLib { javaVersion 21 }\n" +
                    "  ]\n}\n",
            )
            fx.open(appUri, "java17Lib {}\n")
            fx.awaitIdle()

            val thrown = shouldThrow<ResponseErrorException> {
                fx.coordinator.computeRename(appUri, Position(0, 3), "java21Lib")
            }
            thrown.responseError.message.contains("already exists") shouldBe true
        }

        test("rename to an invalid config identifier is a silent no-op") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n")
            fx.open(appUri, "java17Lib {}\n")
            fx.awaitIdle()

            val edit = fx.coordinator.computeRename(appUri, Position(0, 3), "bad name").get()
            edit.changes.orEmpty().isEmpty() shouldBe true
        }

        test("rename refuses when the preset is defined only in a read-only plugin descriptor") {
            val (fx, ws) = fixtureWithPlugins(
                PluginDefault("com.example.tool", "presets [\n  toolLib: javaLib { javaVersion 17 }\n]", emptyList()),
            )
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "toolLib {}\n")
            fx.awaitIdle()

            val thrown = shouldThrow<ResponseErrorException> {
                fx.coordinator.computeRename(appUri, Position(0, 3), "corpToolLib")
            }
            thrown.responseError.message.contains("read-only") shouldBe true

            fx.coordinator.computePrepareRename(appUri, Position(0, 3)) shouldBe null
        }
    }

    context("a schema-side rename never reaches an invocation") {
        // An invocation resolves to the declaration's type but spells the preset; see `PresetSupport.headSpellsScope`.

        /**
         * Renames the schema name at [needle] to `zz` and asks for its references. Asserts that [invocationUri] is in
         * neither, and that [literalUri], when given, is in both.
         */
        fun assertSchemaSideSkipsInvocation(
            fx: CoordinatorFixture,
            ws: File,
            needle: String,
            invocationUri: String,
            literalUri: String?,
        ) {
            val schemaUri = uriOf(File(ws, "schemas/s.xdls"))
            val cursor = offsetToPosition(schema, schema.indexOf(needle))

            val edit = fx.coordinator.computeRename(schemaUri, cursor, "zz").get()
            edit.changes[invocationUri].orEmpty() shouldBe emptyList()
            if (literalUri != null) edit.changes[literalUri].orEmpty().map { it.newText } shouldBe listOf("zz")

            val refs = fx.coordinator.computeReferences(schemaUri, cursor, includeDeclaration = true)
            refs.none { it.uri == invocationUri } shouldBe true
            if (literalUri != null) refs.count { it.uri == literalUri } shouldBe 1
        }

        test("a schema-side rename and references leave a ROOT-headed preset invocation alone") {
            val (fx, ws) = fixtureWithSchema()
            fx.open(uriOf(File(ws, "schemas/s.xdls")), schema)
            fx.open(uriOf(File(ws, "settings.gradle.xdl")), "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n")
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val libUri = uriOf(File(ws, "lib.gradle.xdl"))
            fx.open(appUri, "java17Lib {}\n")
            fx.open(libUri, "javaLib {}\n")
            fx.awaitIdle()

            assertSchemaSideSkipsInvocation(fx, ws, "javaLib {", invocationUri = appUri, literalUri = libUri)
        }

        test("a schema-side rename and references leave a RECORD-headed preset invocation alone") {
            val (fx, ws) = fixtureWithSchema()
            fx.open(uriOf(File(ws, "schemas/s.xdls")), schema)
            fx.open(uriOf(File(ws, "settings.gradle.xdl")), "settings {\n  presets [\n    bigMem: Jvm { memory 4096 }\n  ]\n}\n")
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "project {\n  jvm bigMem {}\n}\n")
            fx.awaitIdle()

            // The record's name is written in no configuration, since the `Jvm`-typed `jvm` takes no typed head.
            assertSchemaSideSkipsInvocation(fx, ws, "Jvm {", invocationUri = appUri, literalUri = null)
        }

        test("a schema-side rename and references leave an EXTENSION-headed preset invocation alone") {
            val (fx, ws) = fixtureWithSchema()
            fx.open(uriOf(File(ws, "schemas/s.xdls")), schema)
            fx.open(uriOf(File(ws, "settings.gradle.xdl")), "settings {\n  presets [\n    auditPack: Audit { level 5 }\n  ]\n}\n")
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val libUri = uriOf(File(ws, "lib.gradle.xdl"))
            fx.open(appUri, "project {\n  auditPack {}\n}\n")
            fx.open(libUri, "project {\n  audit {}\n}\n")
            fx.awaitIdle()

            assertSchemaSideSkipsInvocation(fx, ws, "audit {", invocationUri = appUri, literalUri = libUri)
        }
    }

    context("the atomicity guard") {
        // A configuration that does not parse mentions the preset; see `renamePartialGuard` in `Coordinator.kt`.

        test("rename refuses to silently half-apply when a claimed doc mentioning the preset name fails to parse") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val brokenUri = uriOf(File(ws, "broken.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n")
            fx.open(appUri, "java17Lib {}\n")
            // An unclosed brace.
            fx.open(brokenUri, "java17Lib {\n  javaVersion 17\n")
            fx.awaitIdle()

            val edit = fx.coordinator.computeRename(appUri, Position(0, 3), "corp17Lib").get()

            // The client of the fixture dismisses the dialog that asks whether to apply a partial rename.
            edit.changes.orEmpty().isEmpty() shouldBe true
        }
    }

    context("a preset declared in a local plugin's own descriptor") {
        // The descriptor is in one context and its invocations in another; see `consumingContextsFor` in
        // `Coordinator.kt`.

        val pluginSchema = """
            root PluginDescriptor {
              plugin {
                presets: [String: default]?
              }
            }
            root JavaLibrary {
              javaLib {
                javaVersion: Int = 11
              }
            }
        """.trimIndent() + "\n"

        class CrossContextFixture {
            val pool = DocumentPool()
            val contexts = ContextSet(pool)
            val store = DocumentStore()
            val coordinator = Coordinator(store, pool, contexts, DiagnosticsPublisher { null })
            fun open(uri: String, text: String) = coordinator.onDidOpen(TextDocumentItem(uri, "xdl", 1, text))
            fun awaitIdle() = check(coordinator.awaitIdle()) { "coordinator did not go idle" }
        }

        /**
         * The context of a local plugin's sources, with its schema and its descriptor, and the context of a build that
         * applies the plugin, by a member and a `pluginDefaults` entry. The fixture spells the kinds `schemaSources`
         * and `buildScripts`, which name no universe kind (`docs/specs/multiverse-manifest.md` §4.1).
         */
        fun crossContextFixture(): Triple<CrossContextFixture, File, File> {
            val ws = tempdir().realpathed()
            val pluginDir = File(ws, "build-logic/src/main/xdl").apply { mkdirs() }
            val schemaFile = File(pluginDir, "lib.xdls").apply { writeText(pluginSchema) }
            val descriptor = File(pluginDir, "my-plugin.xdl").apply {
                writeText("plugin {\n  presets [\n    java21Lib: javaLib { javaVersion 21 }\n  ]\n}\n")
            }
            val consumerRoot = File(ws, "consumer").apply { mkdirs() }
            val fx = CrossContextFixture()
            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    ContextManifest(
                        id = "schemas:my-plugin", displayName = "schemas:my-plugin", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(pluginDir.toPath(), listOf("*.xdls", "*.xdl"))),
                        members = listOf(MemberRef(uriOf(schemaFile), readOnly = false)),
                    ),
                    ContextManifest(
                        id = "build:consumer", displayName = "build:consumer", kind = "buildScripts",
                        selectors = listOf(FileSelector.ConfigScripts(consumerRoot.toPath())),
                        members = listOf(MemberRef(uriOf(schemaFile), readOnly = false)),
                        defaultsHosts = listOf(DefaultsHost(consumerRoot.toPath(), "settings.gradle.xdl")),
                        pluginDefaults = listOf(PluginDefault("my-plugin", "", emptyList())),
                    ),
                ),
            )
            return Triple(fx, consumerRoot, descriptor)
        }

        test("cross-context: references from the consuming build's top-level invocation head find the plugin descriptor's key and every consuming build script") {
            val (fx, consumerRoot, descriptor) = crossContextFixture()
            val libFile = File(consumerRoot, "lib/build.gradle.xdl").apply { parentFile.mkdirs(); writeText("java21Lib {}\n") }
            val appFile = File(consumerRoot, "app/build.gradle.xdl").apply { parentFile.mkdirs(); writeText("java21Lib {}\n") }
            val libUri = uriOf(libFile)
            fx.open(libUri, libFile.readText())
            fx.awaitIdle()

            val refs = fx.coordinator.computeReferences(libUri, Position(0, 3), includeDeclaration = true)

            refs.any { it.uri == uriOf(descriptor) } shouldBe true
            refs.any { it.uri == libUri } shouldBe true
            refs.any { it.uri == uriOf(appFile) } shouldBe true
        }

        test("cross-context: rename from the consuming build's top-level invocation head updates the plugin descriptor's key and every consuming build script") {
            val (fx, consumerRoot, descriptor) = crossContextFixture()
            val libFile = File(consumerRoot, "lib/build.gradle.xdl").apply { parentFile.mkdirs(); writeText("java21Lib {}\n") }
            val appFile = File(consumerRoot, "app/build.gradle.xdl").apply { parentFile.mkdirs(); writeText("java21Lib {}\n") }
            val libUri = uriOf(libFile)
            fx.open(libUri, libFile.readText())
            fx.awaitIdle()

            val edit = fx.coordinator.computeRename(libUri, Position(0, 3), "java21LibCorp").get()

            edit.changes[uriOf(descriptor)].orEmpty().any { it.newText == "java21LibCorp" } shouldBe true
            edit.changes[libUri].orEmpty().any { it.newText == "java21LibCorp" } shouldBe true
            edit.changes[uriOf(appFile)].orEmpty().any { it.newText == "java21LibCorp" } shouldBe true
        }

        test("cross-context: rename from the plugin descriptor's own defining key produces the same edit set") {
            val (fx, consumerRoot, descriptor) = crossContextFixture()
            val libFile = File(consumerRoot, "lib/build.gradle.xdl").apply { parentFile.mkdirs(); writeText("java21Lib {}\n") }
            val appFile = File(consumerRoot, "app/build.gradle.xdl").apply { parentFile.mkdirs(); writeText("java21Lib {}\n") }
            fx.open(uriOf(libFile), libFile.readText())
            val descriptorText = descriptor.readText()
            fx.open(uriOf(descriptor), descriptorText)
            fx.awaitIdle()

            val keyPos = offsetToPosition(descriptorText, descriptorText.indexOf("java21Lib:"))
            val edit = fx.coordinator.computeRename(uriOf(descriptor), keyPos, "java21LibCorp").get()

            edit.changes[uriOf(descriptor)].orEmpty().any { it.newText == "java21LibCorp" } shouldBe true
            edit.changes[uriOf(libFile)].orEmpty().any { it.newText == "java21LibCorp" } shouldBe true
            edit.changes[uriOf(appFile)].orEmpty().any { it.newText == "java21LibCorp" } shouldBe true
        }
    }
})
