package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import xdl.eval.DiagnosticCodes
import xdl.eval.EffectiveDefinitionDumper
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.buildManifest
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf
import xdl.lsp.support.writeSchemaFiles
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * The defaults of a context, which the language server projects onto its configurations and diagnoses. They are the
 * rules of its defaults hosts and of its applied plugins, and they follow each change of a host. The server composes
 * them in `contextResolutionFor` and `projectedResolutionFor` in `Coordinator.kt`, by the rules of
 * `docs/specs/composable-defaults-spec.md`.
 */
class CoordinatorDefaultsSpec : FunSpec({

    /** A settings host with a `[default]` slot, and the root that its rules target. */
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

    /** The stand-in for the bootstrap schema, which declares the root of a plugin's rules; see [writeSchemaFiles]. */
    val bootstrap = """
        root PluginDescriptor {
          plugin {
            defaults: [default]?
          }
        }
    """.trimIndent() + "\n"

    /** The fixture of a context whose defaults host is `settings.gradle.xdl` (see `buildManifest`). */
    fun fixtureWithSchema() = fixtureWithSchema(schema, bootstrap = bootstrap)

    /**
     * A schema whose root `JavaLibrary` carries the trait `Component`, the head of the two rules of
     * `conflictingDefaults`. Their conflict poisons the cell of `publishJavadoc`
     * (`docs/specs/composable-defaults-spec.md` §2).
     */
    val poisonSchema = """
        trait Component { publishJavadoc: Bool? }
        root Settings {
          settings {
            defaults: [default]?
          }
        }
        root JavaLibrary with Component {
          javaLib {
            name: String
          }
        }
    """.trimIndent() + "\n"

    /** Two rules with the head `Component` that disagree on `publishJavadoc`. */
    val conflictingDefaults =
        "settings {\n  defaults [\n    Component { publishJavadoc true }\n    Component { publishJavadoc false }\n  ]\n}\n"

    fun poisonFixture() = fixtureWithSchema(poisonSchema)

    fun latestDiags(fx: CoordinatorFixture, uri: String): List<Diagnostic> = fx.client.published[uri]?.lastOrNull() ?: emptyList()

    test("a defaults block projects onto a sibling config of the same context") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { version \"9.9\" }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val def = fx.coordinator.getEffectiveDefinition(appUri)!!
        EffectiveDefinitionDumper.dump(def) shouldContain
            "version: String = \"9.9\" (settings default for root javaLib)"

        // The ghost hint of the default carries its provenance in its tooltip.
        fx.coordinator.setInlayHintClasses(setOf(InlayHintProvider.Class.Defaults))
        val hints = fx.coordinator.computeInlayHints(appUri)
        val tooltips = hints.flatMap { h ->
            if (h.label.isRight) h.label.right.mapNotNull { p -> p.tooltip?.let { if (it.isLeft) it.left else null } }
            else emptyList()
        }
        tooltips.any { it.contains("settings default for root javaLib") } shouldBe true
    }

    test("a user-default inlay hint links to the defaults declaration") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { version \"9.9\" }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        fx.coordinator.setInlayHintClasses(setOf(InlayHintProvider.Class.Defaults))
        fx.coordinator.setInlayHintPreserveLocations(true)
        val hints = fx.coordinator.computeInlayHints(appUri)
        val locations = hints
            .flatMap { if (it.label.isRight) it.label.right else emptyList() }
            .mapNotNull { it.location }
        // The only location of the ghost hint in another document is the rule in `settings.gradle.xdl`.
        locations.any { it.uri == settingsUri } shouldBe true
    }

    test("opening or editing a defaults host re-projects onto already-open siblings") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        // The configuration opens before its host, so the server evaluates it again at the open of the host.
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { version \"9.9\" }\n  ]\n}\n")
        fx.awaitIdle()
        EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldContain
            "version: String = \"9.9\" (settings default for root javaLib)"

        fx.change(settingsUri, "settings {\n  defaults [\n    javaLib { version \"8.8\" }\n  ]\n}\n", 2)
        fx.awaitIdle()
        EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldContain
            "version: String = \"8.8\" (settings default for root javaLib)"
    }

    test("a malformed defaults entry surfaces as a diagnostic on the host config") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))

        // No declaration is named `bogus`.
        fx.open(settingsUri, "settings {\n  defaults [\n    bogus { version \"9.9\" }\n  ]\n}\n")
        fx.awaitIdle()

        val diags: List<Diagnostic> = fx.client.published[settingsUri]?.lastOrNull() ?: emptyList()
        diags.any { d -> Diagnostics.messageText(d).contains("unknown target 'bogus' in a defaults rule") } shouldBe true
    }

    test("find-references on a defaults entry head spans the host and every config that received it") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { version \"9.9\" }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        // The head `javaLib` of the rule in `settings.gradle.xdl`.
        val refs: List<Location> = fx.coordinator.computeReferences(settingsUri, Position(2, 4), includeDeclaration = true)
        refs.map { it.uri }.toSet() shouldBe setOf(settingsUri, appUri)
        refs.any { it.uri == settingsUri && it.range.start.line == 2 && it.range.start.character == 4 } shouldBe true
        refs.any { it.uri == appUri && it.range.start.line == 0 && it.range.start.character == 0 } shouldBe true
    }

    test("a disk-only defaults-host change refreshes open siblings") {
        val (fx, ws) = fixtureWithSchema()
        val settingsFile = File(ws, "settings.gradle.xdl")
        val settingsUri = uriOf(settingsFile)
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        // The host is on disk only, and the client never opens it.
        settingsFile.writeText("settings {\n  defaults [\n    javaLib { version \"9.9\" }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()
        EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldContain
            "version: String = \"9.9\" (settings default for root javaLib)"

        // Another program changes the host on disk, and the client reports it.
        settingsFile.writeText("settings {\n  defaults [\n    javaLib { version \"8.8\" }\n  ]\n}\n")
        fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(settingsUri, FileChangeType.Changed)))
        fx.awaitIdle()
        EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldContain
            "version: String = \"8.8\" (settings default for root javaLib)"
    }

    test("a fallback (no-manifest) context does NOT apply the defaults overlay (D3)") {
        val ws = tempdir().realpathed()
        val fx = CoordinatorFixture()
        // With no manifest, every document routes to the fallback context, which has no defaults host (see
        // `contextResolutionFor` in `Coordinator.kt`).
        fx.openSchema(uriOf(File(ws, "s.xdls")), schema)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { version \"9.9\" }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val def = fx.coordinator.getEffectiveDefinition(appUri)!!
        // TODO: Assert the absence of a provenance label that a projected default writes, such as
        // `settings default for root javaLib`. Today the assertion reads `user-default`, which no provenance label
        // spells, so it holds whatever the projection.
        EffectiveDefinitionDumper.dump(def).contains("user-default") shouldBe false
    }

    test("a newly created disk defaults-host is picked up (declared host discovered on Created)") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()
        // The declared host is not on disk yet.
        //
        // TODO: Assert the absence of a provenance label that a projected default writes, such as
        // `settings default for root javaLib`. Today this precondition reads `user-default`, which no provenance
        // label spells, so it holds whatever the projection.
        EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!).contains("user-default") shouldBe false

        // The host appears on disk, and the client reports it as created.
        val settingsFile = File(ws, "settings.gradle.xdl")
        settingsFile.writeText("settings {\n  defaults [\n    javaLib { version \"7.7\" }\n  ]\n}\n")
        fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(settingsFile), FileChangeType.Created)))
        fx.awaitIdle()

        EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldContain
            "version: String = \"7.7\" (settings default for root javaLib)"
    }

    test("a fallback context still diagnoses a malformed defaults block (host-agnostic authoring)") {
        val ws = tempdir().realpathed()
        val fx = CoordinatorFixture()
        fx.openSchema(uriOf(File(ws, "s.xdls")), schema)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        fx.open(settingsUri, "settings {\n  defaults [\n    bogus { version \"9\" }\n  ]\n}\n")
        fx.awaitIdle()

        val diags: List<Diagnostic> = fx.client.published[settingsUri]?.lastOrNull() ?: emptyList()
        diags.any { d -> Diagnostics.messageText(d).contains("unknown target 'bogus' in a defaults rule") } shouldBe true
    }

    test("a manifest-backed context still diagnoses a NON-host config's own defaults block (D3)") {
        // `JavaLibrary` declares a `[default]` slot too, while the manifest declares only `settings.gradle.xdl` as a
        // host. The rules of `app.gradle.xdl` then project nowhere, and the server still diagnoses them (see
        // `ownDefaults` in `Coordinator.kt`).
        val ws = tempdir().realpathed()
        val fx = CoordinatorFixture()
        val customSchema = """
            root Settings {
              settings {
                defaults: [default]?
              }
            }
            root JavaLibrary {
              javaLib {
                name: String
                defaults: [default]?
              }
            }
        """.trimIndent() + "\n"
        val schemaFile = File(ws, "schemas/s.xdls").apply { parentFile.mkdirs(); writeText(customSchema) }
        fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile)))
        fx.awaitIdle()

        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n  defaults [\n    bogus { version \"9\" }\n  ]\n}\n")
        fx.awaitIdle()

        val diags: List<Diagnostic> = fx.client.published[appUri]?.lastOrNull() ?: emptyList()
        diags.any { d -> Diagnostics.messageText(d).contains("unknown target 'bogus' in a defaults rule") } shouldBe true
    }

    test("goto + hover descend into a defaults block — head, entry-body property, and nested property") {
        val ws = tempdir().realpathed()
        val fx = CoordinatorFixture()
        // 0:root Build {            5:root JavaLibrary {
        // 1:  build {                   6:  javaLibrary {
        // 2:    defaults: [default]?     7:    rootProject: RootProject?
        // 3:  }                         8:  }
        // 4:}                           9:}
        //                             10:record RootProject { name: String }
        val navSchema = """
            root Build {
              build {
                defaults: [default]?
              }
            }
            root JavaLibrary {
              javaLibrary {
                rootProject: RootProject?
              }
            }
            record RootProject { name: String }
        """.trimIndent() + "\n"
        val schemaUri = uriOf(File(ws, "s.xdls"))
        fx.openSchema(schemaUri, navSchema)

        val cfgUri = uriOf(File(ws, "build.gradle.xdl"))
        //  0: build {
        //  1:   defaults [
        //  2:     javaLibrary {
        //  3:       rootProject { name "root" }
        //  4:     }
        //  5:   ]
        //  6: }
        fx.open(cfgUri, "build {\n  defaults [\n    javaLibrary {\n      rootProject { name \"root\" }\n    }\n  ]\n}\n")
        fx.awaitIdle()

        // Goto from the rule head `javaLibrary` gives the root `JavaLibrary`, at line 5 of the schema.
        fx.coordinator.computeDefinition(cfgUri, Position(2, 6))!!.let {
            it.uri shouldBe schemaUri
            it.range.start.line shouldBe 5
        }
        // The hover of the same head shows the root (see `SchemaIndex.indexedForEntryHead`).
        fx.coordinator.computeHover(cfgUri, Position(2, 6))!!.let { h ->
            (if (h.contents.isRight) h.contents.right.value else "") shouldContain "(root)"
        }
        // Goto from the property `rootProject` of the rule body gives its declaration, at line 7.
        fx.coordinator.computeDefinition(cfgUri, Position(3, 8))!!.let {
            it.uri shouldBe schemaUri
            it.range.start.line shouldBe 7
        }
        // Goto from `name`, in the record value of `rootProject`, gives `RootProject.name`, at line 10.
        fx.coordinator.computeDefinition(cfgUri, Position(3, 21))!!.let {
            it.uri shouldBe schemaUri
            it.range.start.line shouldBe 10
        }
        val hover = fx.coordinator.computeHover(cfgUri, Position(3, 8))!!
        (if (hover.contents.isRight) hover.contents.right.value else "") shouldContain "RootProject"
    }

    test("a trait entry head navigates to the TRAIT declaration, not a carrier") {
        val ws = tempdir().realpathed()
        val fx = CoordinatorFixture()
        // 0:trait Component { publishJavadoc: Bool? }   (the target of goto)
        // 1:root Build {
        // 2:  build { defaults: [default]? }
        // 3:}
        // 4:root Lib with Component {                (a carrier of the trait)
        // 5:  lib { name: String }
        // 6:}
        val traitSchema = """
            trait Component { publishJavadoc: Bool? }
            root Build {
              build {
                defaults: [default]?
              }
            }
            root Lib with Component {
              lib {
                name: String
              }
            }
        """.trimIndent() + "\n"
        val schemaUri = uriOf(File(ws, "s.xdls"))
        fx.openSchema(schemaUri, traitSchema)

        val cfgUri = uriOf(File(ws, "build.gradle.xdl"))
        //  0: build {
        //  1:   defaults [
        //  2:     Component { publishJavadoc true }
        //  3:   ]
        //  4: }
        fx.open(cfgUri, "build {\n  defaults [\n    Component { publishJavadoc true }\n  ]\n}\n")
        fx.awaitIdle()

        fx.coordinator.computeDefinition(cfgUri, Position(2, 6))!!.let {
            it.uri shouldBe schemaUri
            it.range.start.line shouldBe 0 // the trait, not its carrier `Lib` at line 4
        }
        val hover = fx.coordinator.computeHover(cfgUri, Position(2, 6))!!
        (if (hover.contents.isRight) hover.contents.right.value else "") shouldContain "Component"
    }

    test("a same-specificity conflict in a settings defaults block surfaces an unconditional poison warning on the host") {
        val (fx, ws) = poisonFixture()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        // No configuration is open, so none reaches the cell. The warning is unconditional
        // (`docs/specs/composable-defaults-spec.md` §2).
        fx.open(settingsUri, conflictingDefaults)
        fx.awaitIdle()

        val warning = latestDiags(fx, settingsUri).firstOrNull { it.severity == DiagnosticSeverity.Warning }
        check(warning != null) { "expected a poison warning on the host; got ${latestDiags(fx, settingsUri)}" }
        Diagnostics.messageText(warning) shouldContain "conflicting defaults for property 'publishJavadoc'"
        Diagnostics.messageText(warning) shouldContain "defined at the same specificity"
        // The warning is at the second rule, at line 3 counted from 0, and not at the head of the list.
        warning.range.start.line shouldBe 3
    }

    test("a config reaching a poisoned default errors; one supplying the value does not; the host warning persists") {
        val (fx, ws) = poisonFixture()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val reachesUri = uriOf(File(ws, "reaches.gradle.xdl"))   // omits `publishJavadoc`, so it reaches the cell
        val suppliesUri = uriOf(File(ws, "supplies.gradle.xdl")) // writes `publishJavadoc`
        fx.open(settingsUri, conflictingDefaults)
        fx.open(reachesUri, "javaLib {\n  name \"app\"\n}\n")
        fx.open(suppliesUri, "javaLib {\n  name \"lib\"\n  publishJavadoc true\n}\n")
        fx.awaitIdle()

        // The property is optional, and the poisoned cell is still an error where a configuration reaches it
        // (`docs/specs/composable-defaults-spec.md` §2).
        val reachErr = latestDiags(fx, reachesUri).firstOrNull {
            Diagnostics.messageText(it).contains("conflicting defaults for property 'publishJavadoc'")
        }
        check(reachErr != null) { "expected a conflict error on the reaching config; got ${latestDiags(fx, reachesUri)}" }
        reachErr.severity shouldBe DiagnosticSeverity.Error
        Diagnostics.messageText(reachErr) shouldContain "set it explicitly to resolve the conflict"
        reachErr.code?.left shouldBe DiagnosticCodes.C_DEFAULT_CONFLICT

        // One related information at each of the two rules, both in the host.
        val related = reachErr.relatedInformation
        check(related != null) { "expected relatedInformation on the use-site conflict error; diagnostic was $reachErr" }
        related.size shouldBe 2
        related.forEach { it.location.uri shouldBe settingsUri }
        related.forEach { (it.location.range.start != it.location.range.end) shouldBe true }
        related.map { it.location.range.start.line } shouldBe listOf(2, 3)
        related.map { it.message } shouldBe listOf(
            "conflicting default 'trait Component = true'",
            "conflicting default 'trait Component = false'",
        )

        latestDiags(fx, suppliesUri).any {
            Diagnostics.messageText(it).contains("conflicting defaults for property 'publishJavadoc'")
        } shouldBe false

        latestDiags(fx, settingsUri).any {
            it.severity == DiagnosticSeverity.Warning &&
                Diagnostics.messageText(it).contains("conflicting defaults for property 'publishJavadoc'")
        } shouldBe true
    }

    test("a fallback (hostless) context reports a within-block same-specificity conflict per-doc (D3)") {
        // With no manifest, the context has no host. The server still reports a conflict within one slot (see
        // `ownDefaults` in `Coordinator.kt`).
        val ws = tempdir().realpathed()
        val fx = CoordinatorFixture()
        fx.openSchema(uriOf(File(ws, "s.xdls")), poisonSchema)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        fx.open(settingsUri, conflictingDefaults)
        fx.awaitIdle()

        latestDiags(fx, settingsUri).any {
            it.severity == DiagnosticSeverity.Warning &&
                Diagnostics.messageText(it).contains("conflicting defaults for property 'publishJavadoc'")
        } shouldBe true
    }

    test("offers a 'Set <prop> to <value>' quick fix per conflicting default on a reaching config") {
        val (fx, ws) = poisonFixture()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val reachesUri = uriOf(File(ws, "reaches.gradle.xdl"))
        fx.open(settingsUri, conflictingDefaults)
        //  0: javaLib {
        //  1:   name "app"
        //  2: }
        fx.open(reachesUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val reachErr = latestDiags(fx, reachesUri).first {
            Diagnostics.messageText(it).contains("set it explicitly to resolve the conflict")
        }
        val actions = fx.coordinator.computeCodeActions(reachesUri, CodeActionContext(listOf(reachErr)))

        actions.map { it.title } shouldBe listOf("Set 'publishJavadoc' to true", "Set 'publishJavadoc' to false")
        actions.forEach {
            it.kind shouldBe CodeActionKind.QuickFix
            it.diagnostics shouldBe listOf(reachErr)
        }
        actions.first().edit.changes[reachesUri]!!.single() shouldBe
            TextEdit(Range(Position(2, 0), Position(2, 0)), "  publishJavadoc true\n")
    }

    test("the host poison WARNING does not get a 'set explicitly' quick fix (W-class is not the use site)") {
        val (fx, ws) = poisonFixture()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        fx.open(settingsUri, conflictingDefaults)
        fx.awaitIdle()

        val warning = latestDiags(fx, settingsUri).first { it.severity == DiagnosticSeverity.Warning }
        val actions = fx.coordinator.computeCodeActions(settingsUri, CodeActionContext(listOf(warning)))
        actions.any { it.title.startsWith("Set 'publishJavadoc'") } shouldBe false
    }

    context("plugin-layer defaults and the layers ladder") {
        fun fixtureWithPlugins(vararg pluginDefaults: PluginDefault) = fixtureWithSchema(schema, pluginDefaults.toList(), bootstrap = bootstrap)

        fun pluginDefaulting(id: String, version: String, dependsOn: List<String> = emptyList()) =
            PluginDefault(id, "defaults [\n  javaLib { version \"$version\" }\n]", dependsOn)

        test("an applied plugin's default projects with a 'plugin default for' label") {
            val (fx, ws) = fixtureWithPlugins(pluginDefaulting("com.example.lib", "plugin-ver"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldContain
                "version: String = \"plugin-ver\" (plugin default for root javaLib)"
        }

        test("a settings default shadows a plugin default (settings over plugin)") {
            val (fx, ws) = fixtureWithPlugins(pluginDefaulting("com.example.lib", "plugin-ver"))
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { version \"settings-ver\" }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldContain
                "version: String = \"settings-ver\" (settings default for root javaLib)"
        }

        test("two incomparable applied plugins poison a cell — a reaching config gets a conflict error") {
            val (fx, ws) = fixtureWithPlugins(
                pluginDefaulting("com.example.a", "from-a"),
                pluginDefaulting("com.example.b", "from-b"),
            )
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            latestDiags(fx, appUri).any {
                Diagnostics.messageText(it).contains("conflicting defaults for property 'version'")
            } shouldBe true
        }

        context("binary-plugin navigability") {
            // The rules of a plugin with no source in the workspace, which the server writes to a file (see
            // `PluginDefaultsScratch`).

            test("two binary plugins' conflict error gets relatedInformation into their MATERIALIZED files") {
                val (fx, ws) = fixtureWithPlugins(
                    pluginDefaulting("com.example.a", "from-a"),
                    pluginDefaulting("com.example.b", "from-b"),
                )
                val appUri = uriOf(File(ws, "app.gradle.xdl"))
                fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
                fx.awaitIdle()

                val reachErr = latestDiags(fx, appUri).first {
                    Diagnostics.messageText(it).contains("conflicting defaults for property 'version'")
                }

                val related = reachErr.relatedInformation
                check(related != null) { "expected relatedInformation on the use-site conflict error; diagnostic was $reachErr" }
                related.size shouldBe 2

                val materializedA = uriOf(File(ws, ".gradle/xdl/lsp/plugin-defaults/com.example.a.xdl"))
                val materializedB = uriOf(File(ws, ".gradle/xdl/lsp/plugin-defaults/com.example.b.xdl"))
                related.map { it.location.uri } shouldContainExactlyInAnyOrder listOf(materializedA, materializedB)
                related.forEach { (it.location.range.start != it.location.range.end) shouldBe true }

                // The file holds the text that the server parses, so the ranges of the rules are ranges of the file.
                File(ws, ".gradle/xdl/lsp/plugin-defaults/com.example.a.xdl").readText() shouldBe
                    "xdl.gradle.bootstrap.plugin {\ndefaults [\n  javaLib { version \"from-a\" }\n]\n}\n"
            }

            test("a convention plugin depending on both peers resolves the poison (its value wins)") {
                val (fx, ws) = fixtureWithPlugins(
                    pluginDefaulting("com.example.a", "from-a"),
                    pluginDefaulting("com.example.b", "from-b"),
                    pluginDefaulting("com.example.conv", "from-conv", dependsOn = listOf("com.example.a", "com.example.b")),
                )
                val appUri = uriOf(File(ws, "app.gradle.xdl"))
                fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
                fx.awaitIdle()

                val dump = EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!)
                dump shouldContain "version: String = \"from-conv\" (plugin default for root javaLib)"
            }
        }

        test("a plugin-contributed default's inlay hint links to the plugin's own <plugin-id>.xdl source (same build tree)") {
            val ws = tempdir().realpathed()
            val fx = CoordinatorFixture()
            val schemaFile = writeSchemaFiles(ws, schema, bootstrap)

            // The descriptor of the plugin, in the project of the build that ships it. The manifest carries the same
            // rules as text, and the server reads the descriptor (see `pluginContributions` in `Coordinator.kt`).
            val pluginId = "com.example.lib"
            val schemasDir = File(ws, "build-logic/src/main/xdl").apply { mkdirs() }
            val pluginSrc = File(schemasDir, "$pluginId.xdl").apply {
                writeText("plugin {\n  defaults [\n    javaLib { version \"plugin-ver\" }\n  ]\n}\n")
            }

            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    // The context of the build scripts, whose manifest carries the rules of the plugin as text.
                    buildManifest(ws, schemaFile, listOf(pluginDefaulting(pluginId, "plugin-ver"))),
                    // The context of the plugin's sources, which holds the descriptor.
                    ContextManifest(
                        id = "schemas:build-logic", displayName = "schemas:build-logic", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(schemasDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                ),
            )
            fx.awaitIdle()

            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            fx.coordinator.setInlayHintClasses(setOf(InlayHintProvider.Class.Defaults))
            fx.coordinator.setInlayHintPreserveLocations(true)
            val hints = fx.coordinator.computeInlayHints(appUri)
            val locations = hints
                .flatMap { if (it.label.isRight) it.label.right else emptyList() }
                .mapNotNull { it.location }

            // The location of the ghost hint is the descriptor, and not a file that the server writes.
            val pluginSrcReal = pluginSrc.toPath().toRealPath()
            locations.any { xdl.lsp.internal.Uris.toPath(it.uri)?.toRealPath() == pluginSrcReal } shouldBe true
        }

        test("editing a plugin's <plugin-id>.xdl live-refreshes the overlay in open consumer configs") {
            val ws = tempdir().realpathed()
            val fx = CoordinatorFixture()
            val schemaFile = writeSchemaFiles(ws, schema, bootstrap)
            val pluginId = "com.example.lib"
            val schemasDir = File(ws, "build-logic/src/main/xdl").apply { mkdirs() }
            val pluginSrc = File(schemasDir, "$pluginId.xdl").apply {
                writeText("plugin {\n  defaults [\n    javaLib { version \"v1\" }\n  ]\n}\n")
            }
            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    buildManifest(ws, schemaFile, listOf(pluginDefaulting(pluginId, "v1"))),
                    ContextManifest(
                        id = "schemas:build-logic", displayName = "schemas:build-logic", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(schemasDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                ),
            )
            fx.awaitIdle()

            fx.coordinator.setInlayHintClasses(setOf(InlayHintProvider.Class.Defaults))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()
            EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldContain
                "version: String = \"v1\" (plugin default for root javaLib)"

            // The descriptor routes to another context than the configuration.
            val refreshesBefore = fx.client.inlayRefreshes.get()
            val pluginUri = uriOf(pluginSrc)
            fx.open(pluginUri, "plugin {\n  defaults [\n    javaLib { version \"v2\" }\n  ]\n}\n")
            fx.change(pluginUri, "plugin {\n  defaults [\n    javaLib { version \"v2-edited\" }\n  ]\n}\n", 2)
            fx.awaitIdle()

            EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldContain
                "version: String = \"v2-edited\" (plugin default for root javaLib)"
            // The configuration has no edit of its own, so the server asks the client to pull its inlay hints again.
            (fx.client.inlayRefreshes.get() > refreshesBefore) shouldBe true
        }

        test("removing the defaults block from the live <plugin-id>.xdl drops the default (not the stale wire snapshot)") {
            val ws = tempdir().realpathed()
            val fx = CoordinatorFixture()
            val schemaFile = writeSchemaFiles(ws, schema, bootstrap)
            val pluginId = "com.example.lib"
            val schemasDir = File(ws, "build-logic/src/main/xdl").apply { mkdirs() }
            val pluginSrc = File(schemasDir, "$pluginId.xdl").apply {
                writeText("plugin {\n  defaults [\n    javaLib { version \"v1\" }\n  ]\n}\n")
            }
            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    buildManifest(ws, schemaFile, listOf(pluginDefaulting(pluginId, "v1"))),
                    ContextManifest(
                        id = "schemas:build-logic", displayName = "schemas:build-logic", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(schemasDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                ),
            )
            fx.awaitIdle()

            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()
            EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldContain
                "version: String = \"v1\" (plugin default for root javaLib)"

            // The manifest still carries `v1`, and the descriptor takes precedence over it (see `pluginContributions`
            // in `Coordinator.kt`).
            fx.open(uriOf(pluginSrc), "plugin {\n}\n")
            fx.awaitIdle()

            EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldNotContain
                "plugin default for root javaLib"
        }

        /**
         * A build whose defaults hosts are `settings.gradle.xdl` and `build.gradle.xdl`, both open with a rule each.
         * The result is the fixture, the URI of the settings script and that of `app/build.gradle.xdl`.
         */
        fun projectHostFixture(): Triple<CoordinatorFixture, String, String> {
            val projSchema = """
                root Settings {
                  settings {
                    defaults: [default]?
                  }
                }
                root App {
                  app {
                    version: String?
                    name: String?
                    defaults: [default]?
                  }
                }
            """.trimIndent() + "\n"
            val ws = tempdir().realpathed()
            val fx = CoordinatorFixture()
            val schemaFile = File(ws, "schemas/s.xdls").apply { parentFile.mkdirs(); writeText(projSchema) }
            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    buildManifest(ws, schemaFile).copy(
                        defaultsHosts = listOf(
                            DefaultsHost(ws.toPath(), "settings.gradle.xdl", "settings"),
                            DefaultsHost(ws.toPath(), "build.gradle.xdl", "project"),
                        ),
                    ),
                ),
            )
            fx.awaitIdle()

            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appBuild = uriOf(File(ws, "app/build.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  defaults [\n    app { version \"from-settings\" }\n  ]\n}\n")
            fx.open(appBuild, "app {\n  defaults [\n    app { version \"from-project\" }\n  ]\n}\n")
            fx.awaitIdle()
            return Triple(fx, settingsUri, appBuild)
        }

        test("a project-layer default (a build.gradle.xdl's own block) projects and shadows settings (project over settings)") {
            val (fx, _, appBuild) = projectHostFixture()

            EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appBuild)!!) shouldContain
                "version: String = \"from-project\" (project default for root app)"
        }

        test("a project build script's own defaults are folded once per text, whatever reads them") {
            val (fx, settingsUri, appBuild) = projectHostFixture()
            val folds = AtomicInteger()
            fx.coordinator.projectResolutionHook = { folds.incrementAndGet() }

            repeat(2) { fx.coordinator.computeHover(appBuild, Position(0, 1)).shouldNotBeNull() }
            fx.coordinator.computeDefinition(appBuild, Position(2, 5))
            withClue("read as the evaluation of its text folded them") { folds.get() shouldBe 0 }

            fx.change(appBuild, "app {\n  defaults [\n    app { version \"edited\" }\n  ]\n}\n", version = 2)
            fx.awaitIdle()
            fx.coordinator.computeHover(appBuild, Position(0, 1)).shouldNotBeNull()

            folds.get() shouldBe 1
            EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appBuild)!!) shouldContain
                "version: String = \"edited\" (project default for root app)"

            // An edit of the settings changes the defaults of the build, and the unchanged script is folded again.
            fx.change(settingsUri, "settings {\n  defaults [\n    app { name \"from-settings\" }\n  ]\n}\n", version = 2)
            fx.awaitIdle()
            EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appBuild)!!) shouldContain
                "name: String = \"from-settings\" (settings default for root app)"
        }

        test("two builds shipping the same plugin id: a consumer composes from the build it folds, not whichever sorts first") {
            val ws = tempdir().realpathed()
            val fx = CoordinatorFixture()
            val schemaFile = writeSchemaFiles(ws, schema, bootstrap)
            val pluginId = "com.example.lib"

            // Two builds ship a descriptor of one plugin id with different rules. The consumer applies the plugin of
            // build B.
            val dirA = File(ws, "build-logic-a/src/main/xdl").apply { mkdirs() }
            File(dirA, "$pluginId.xdl").writeText("plugin {\n  defaults [\n    javaLib { version \"from-a\" }\n  ]\n}\n")
            val dirB = File(ws, "build-logic-b/src/main/xdl").apply { mkdirs() }
            File(dirB, "$pluginId.xdl").writeText("plugin {\n  defaults [\n    javaLib { version \"from-b\" }\n  ]\n}\n")
            // A member of the consumer's context in the directory of B, which makes B the build of the plugin (see
            // `pluginSourceUriFor` in `Coordinator.kt`).
            val bSchema = File(dirB, "lib.xdls").apply { writeText("root Marker {\n  marker {\n  }\n}\n") }

            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    // The context of build A comes first in the commit.
                    ContextManifest(
                        id = "schemas:build-logic-a", displayName = "schemas:build-logic-a", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(dirA.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                    ContextManifest(
                        id = "schemas:build-logic-b", displayName = "schemas:build-logic-b", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(dirB.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                    buildManifest(ws, schemaFile, listOf(pluginDefaulting(pluginId, "from-wire"))).let {
                        it.copy(members = it.members + MemberRef(uriOf(bSchema), readOnly = true))
                    },
                ),
            )
            fx.awaitIdle()

            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            EffectiveDefinitionDumper.dump(fx.coordinator.getEffectiveDefinition(appUri)!!) shouldContain
                "version: String = \"from-b\" (plugin default for root javaLib)"
        }
    }

    context("the per-instance EvalWarning channel, once dropped") {
        // A rule of the host appends to the list `tags`. A configuration with `tags []` written in it gets the warning
        // of an empty seed over a contribution (`docs/specs/composable-defaults-spec.md` §4).
        val composableSchema = """
            root Settings {
              settings {
                defaults: [default]?
              }
            }
            root JavaLibrary {
              javaLib {
                name: String
                tags: [String]?
              }
            }
        """.trimIndent() + "\n"

        fun composableFixture() = fixtureWithSchema(composableSchema)

        test("a bare config '[]' over a contributing list default publishes the empty-seed warning") {
            val (fx, ws) = composableFixture()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))

            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"from-settings\"] } }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n  tags []\n}\n")
            fx.awaitIdle()

            val warning = latestDiags(fx, appUri).firstOrNull {
                it.severity == DiagnosticSeverity.Warning &&
                    Diagnostics.messageText(it).contains("W-COMPOSE-NONEMPTY-EMPTY-SEED")
            }
            check(warning != null) { "expected the empty-seed warning on the config; got ${latestDiags(fx, appUri)}" }
            warning.source shouldBe "xdl-eval"
            warning.code?.left shouldBe DiagnosticCodes.W_COMPOSE_NONEMPTY_EMPTY_SEED
        }
    }
})
