package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain as shouldContainItem
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import io.kotest.assertions.throwables.shouldThrow
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf
import java.io.File

/**
 * The features of the server at a preset reference, a head or a property name inside a preset's rule body that names
 * another preset (`docs/specs/presets-spec.md` §14). The tests assert that completion, hover, goto, find-references,
 * rename and the diagnostics serve such a site as they serve an invocation.
 */
class CoordinatorPresetBundlesSpec : FunSpec({

    val schema = """
        trait Widgetable { placeholder: Bool? }
        trait Auditable { flag: Bool? }
        extension MyExtension for Widgetable {
          myExtension {
            option1: Bool = false
            option2: Int = 0
            dep: Dep?
          }
        }
        extension Audit with Auditable for Auditable {
          audit {
            level: Int = 1
          }
        }
        extension Notify for Auditable {
          notify {
            channel: String = "email"
          }
        }
        root MyRoot with Widgetable {
          myRoot {
            debug: Bool = true
          }
        }
        record Dep {
          tag: String = "none"
        }
        record SelfRec {
          child: SelfRec?
        }
        record Holder {
          s: SelfRec?
        }
        record RA {
          b: RB?
        }
        record RB {
          a: RA?
        }
        root DepHolder {
          depHolder {
            dep: Dep?
          }
        }
        root Settings {
          settings {
            defaults: [default]?
            presets: [String: default]?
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

    fun latestDiags(fx: xdl.lsp.support.CoordinatorFixture, uri: String): List<Diagnostic> =
        fx.client.published[uri]?.lastOrNull() ?: emptyList()

    fun hoverText(hover: org.eclipse.lsp4j.Hover?): String =
        hover?.contents?.let { if (it.isRight) it.right.value else "" } ?: ""

    context("completion inside preset rule bodies") {
        test("activation-position completion inside a named rule body offers a reference to an extension-headed preset") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n" +
                "    myExtensionPreset: myExtension { option1 true }\n" +
                "    myRootPreset: myRoot {\n      \n    }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("myRoot {\n      \n") + "myRoot {\n      ".length)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            val labels = items.map { it.label }
            // A property of the rule's root, offered beside the reference.
            labels shouldContainItem "debug"
            val refItem = items.firstOrNull { it.label == "myExtensionPreset" }
            check(refItem != null) { "expected a 'myExtensionPreset' reference item; got $labels" }
            refItem.detail shouldBe "preset → extension myExtension"
        }

        test("value-position completion inside a named rule body offers a reference to a record-headed preset") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            // The reference is written in full, with its body. The settings document is the source of the preset
            // table, and a text that does not parse empties the table that the request reads. The cursor is inside
            // the written head, where a user who replaces the name puts it.
            val text = "settings {\n  presets [\n" +
                "    depPreset: Dep { tag \"value\" }\n" +
                "    holderPreset: DepHolder { dep depPreset {} }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("depPreset {}") + 1)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            val item = items.firstOrNull { it.label == "depPreset" }
            check(item != null) { "expected a 'depPreset' reference item; got ${items.map { it.label }}" }
            item.detail shouldBe "preset → record Dep"
        }

        test("value-position rule-body completion excludes the self-reference (1-cycle)") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            // `child` holds a reference to another preset, so that the text parses and `selfPreset` composes. A
            // written self-reference would be a cycle, which poisons `selfPreset` and removes it from every list of
            // candidates. The test then asserts only that completion omits the name that the rule defines; see
            // `ruleKeyName` in `CompletionContext`.
            val text = "settings {\n  presets [\n" +
                "    otherPreset: SelfRec {  }\n" +
                "    placeholderPreset: SelfRec {  }\n" +
                "    selfPreset: SelfRec { child placeholderPreset {} }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("placeholderPreset {}") + 1)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            val labels = items.map { it.label }
            labels shouldContainItem "otherPreset"
            labels shouldContainItem "placeholderPreset"
            labels.contains("selfPreset") shouldBe false
        }

        test("activation-position rule-body completion excludes the self-reference (1-cycle)") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n" +
                "    notifyPreset: Notify { channel \"slack\" }\n" +
                "    auditPreset: Audit {\n      \n    }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("Audit {\n      \n") + "Audit {\n      ".length)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            val labels = items.map { it.label }
            labels shouldContainItem "notifyPreset"
            labels.contains("auditPreset") shouldBe false
        }

        test("an ambient [default] list rule body offers no reference items at activation position") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n" +
                "    myExtensionPreset: myExtension { option1 true }\n" +
                "  ]\n  defaults [\n" +
                "    myRoot {\n      \n    }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("myRoot {\n      \n", text.indexOf("defaults [")) + "myRoot {\n      ".length)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            val labels = items.map { it.label }
            labels shouldContainItem "debug"
            labels.contains("myExtensionPreset") shouldBe false
        }

        test("an ambient [default] list rule body offers no reference items at value position") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            // The reference is written in full, as in the test of a reference at a value position above.
            val text = "settings {\n  presets [\n" +
                "    depPreset: Dep { tag \"value\" }\n" +
                "  ]\n  defaults [\n" +
                "    depHolder { dep depPreset {} }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("depPreset {}", text.indexOf("defaults [")) + 1)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            items.none { it.label == "depPreset" } shouldBe true
        }
    }

    context("hover and goto on a reference head") {
        test("hover on a value-position reference head resolves the referenced record preset") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n" +
                "    depPreset: Dep { tag \"value\" }\n" +
                "    holderPreset: DepHolder { dep depPreset {} }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("depPreset {}") + 1)
            val hover = fx.coordinator.computeHover(settingsUri, cursor)
            val out = hoverText(hover)
            out shouldContain "Preset 'depPreset'"
            out shouldContain "record `Dep`"
        }

        test("goto-definition on a value-position reference head lands on the referenced map-entry key") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n" +
                "    depPreset: Dep { tag \"value\" }\n" +
                "    holderPreset: DepHolder { dep depPreset {} }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("depPreset {}") + 1)
            val location = fx.coordinator.computeDefinition(settingsUri, cursor)
            check(location != null) { "expected a goto-definition location for the depPreset reference" }
            location.uri shouldBe settingsUri
            location.range.start shouldBe keyPositionIn(text, "depPreset")
        }

        test("hover on an activation-position reference head resolves the referenced extension preset") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n" +
                "    myExtensionPreset: myExtension { option1 true  option2 42 }\n" +
                "    myRootPreset: myRoot {\n      myExtensionPreset {}\n    }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("myExtensionPreset {}") + 1)
            val hover = fx.coordinator.computeHover(settingsUri, cursor)
            val out = hoverText(hover)
            out shouldContain "Preset 'myExtensionPreset'"
            out shouldContain "extension `myExtension`"
        }

        test("goto-definition on an activation-position reference head lands on the referenced map-entry key") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n" +
                "    myExtensionPreset: myExtension { option1 true  option2 42 }\n" +
                "    myRootPreset: myRoot {\n      myExtensionPreset {}\n    }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("myExtensionPreset {}") + 1)
            val location = fx.coordinator.computeDefinition(settingsUri, cursor)
            check(location != null) { "expected a goto-definition location for the myExtensionPreset reference" }
            location.uri shouldBe settingsUri
            location.range.start shouldBe keyPositionIn(text, "myExtensionPreset")
        }

        test("hover on a reference to a poisoned name renders the poison") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n" +
                "    selfPreset: SelfRec { child selfPreset {} }\n" +
                "    clean: Holder { s selfPreset {} }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.lastIndexOf("selfPreset {}") + 1)
            val hover = fx.coordinator.computeHover(settingsUri, cursor)
            val out = hoverText(hover)
            out shouldContain "Preset 'selfPreset'"
            out shouldContain "conflicting defaults"
            out shouldContain "preset reference cycle"
        }
    }

    context("find-references and rename include reference sites") {
        test("find-references from a reference head finds the defining key, the project invocation, and the reference site") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n" +
                "    q: Dep { tag \"settings-value\" }\n" +
                "    p: myExtension { dep q {} }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.open(appUri, "depHolder {\n  dep q {}\n}\n")
            fx.awaitIdle()

            val cursor = offsetToPosition(settingsText, settingsText.indexOf("dep q {}") + "dep ".length)
            val refs = fx.coordinator.computeReferences(settingsUri, cursor, includeDeclaration = true)

            val keyPos = keyPositionIn(settingsText, "q")
            refs.any { it.uri == settingsUri && it.range.start == keyPos } shouldBe true
            refs.any { it.uri == appUri } shouldBe true
            // The defining key and the reference in `p`'s body, beside the invocation in `app.gradle.xdl`.
            refs.count { it.uri == settingsUri } shouldBe 2
        }

        test("rename of a referenced preset updates the defining key, the project invocation, and every reference site") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n" +
                "    q: Dep { tag \"settings-value\" }\n" +
                "    p: myExtension { dep q {} }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.open(appUri, "depHolder {\n  dep q {}\n}\n")
            fx.awaitIdle()

            val cursor = offsetToPosition(settingsText, settingsText.indexOf("dep q {}") + "dep ".length)
            val edit = fx.coordinator.computeRename(settingsUri, cursor, "qq").get()

            val settingsEdits = edit.changes[settingsUri].orEmpty()
            settingsEdits.count { it.newText == "qq" } shouldBe 2 // the defining key and the reference in `p`
            val appEdits = edit.changes[appUri].orEmpty()
            appEdits.any { it.newText == "qq" } shouldBe true
        }

        test("rename initiated from the defining key of a referenced preset reaches the same reference site") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n" +
                "    q: Dep { tag \"settings-value\" }\n" +
                "    p: myExtension { dep q {} }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.awaitIdle()

            val keyPos = keyPositionIn(settingsText, "q")
            val edit = fx.coordinator.computeRename(settingsUri, keyPos, "qq").get()
            edit.changes[settingsUri].orEmpty().count { it.newText == "qq" } shouldBe 2
        }
    }

    context("cycle and propagation diagnostics publish on the defining document") {
        test("a reference cycle publishes a W-class warning on the defining document at the cycle's own key") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n" +
                "    ra: RA { b rb {} }\n" +
                "    rb: RB { a ra {} }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val diags = latestDiags(fx, settingsUri)
            val warning = diags.firstOrNull { Diagnostics.messageText(it).contains("preset reference cycle") }
            check(warning != null) { "expected a cycle warning; got ${diags.map { Diagnostics.messageText(it) }}" }
            Diagnostics.messageText(warning).shouldContain("ra → rb → ra")
            warning.range.start shouldBe keyPositionIn(text, "ra")
        }

        test("a self-reference publishes a 1-cycle warning on the defining document") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n" +
                "    selfPreset: SelfRec { child selfPreset {} }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val diags = latestDiags(fx, settingsUri)
            val warning = diags.firstOrNull { Diagnostics.messageText(it).contains("preset reference cycle") }
            check(warning != null) { "expected a self-cycle warning; got ${diags.map { Diagnostics.messageText(it) }}" }
            Diagnostics.messageText(warning).shouldContain("selfPreset → selfPreset")
        }

        test("referencing a poisoned name publishes a located error at the reference site on the defining document") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n" +
                "    selfPreset: SelfRec { child selfPreset {} }\n" +
                "    clean: Holder { s selfPreset {} }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val diags = latestDiags(fx, settingsUri)
            val error = diags.firstOrNull {
                it.severity == DiagnosticSeverity.Error && Diagnostics.messageText(it).contains("conflicting preset 'selfPreset'")
            }
            check(error != null) { "expected a located error for the poisoned reference; got ${diags.map { Diagnostics.messageText(it) }}" }
            val refHeadPos = offsetToPosition(text, text.lastIndexOf("selfPreset {}"))
            error.range.start shouldBe refHeadPos
        }

        test("an ambient rule referencing a preset is an error that says presets can't be invoked there (R1 narrowing)") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n" +
                "    myExtensionPreset: myExtension { option1 true }\n" +
                "  ]\n  defaults [\n" +
                "    myRoot {\n      myExtensionPreset {}\n    }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val diags = latestDiags(fx, settingsUri)
            diags.any { Diagnostics.messageText(it).contains("preset 'myExtensionPreset' cannot be invoked in a defaults rule") } shouldBe true
        }
    }

    context("cross-context: a settings preset referencing a plugin-shipped name") {
        test("cross-context: completion inside a settings rule body offers a plugin-shipped extension reference") {
            val (fx, ws) = fixtureWithPlugins(
                PluginDefault("com.example.tool", "presets [\n  auditToolPreset: myExtension { option1 true }\n]", emptyList()),
            )
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n    bundlePreset: myRoot {\n      \n    }\n  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("myRoot {\n      \n") + "myRoot {\n      ".length)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            items.any { it.label == "auditToolPreset" } shouldBe true
        }

        test("cross-context: hover on a reference to a plugin-shipped name resolves it") {
            val (fx, ws) = fixtureWithPlugins(
                PluginDefault("com.example.tool", "presets [\n  auditToolPreset: myExtension { option1 true }\n]", emptyList()),
            )
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n    bundlePreset: myRoot {\n      auditToolPreset {}\n    }\n  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("auditToolPreset {}") + 1)
            val hover = fx.coordinator.computeHover(settingsUri, cursor)
            val out = hoverText(hover)
            out shouldContain "Preset 'auditToolPreset'"
            out shouldContain "extension `myExtension`"
        }

        test("cross-context: renaming a plugin-shipped referenced name refuses (read-only defining site), with reference sites counted") {
            val (fx, ws) = fixtureWithPlugins(
                PluginDefault("com.example.tool", "presets [\n  auditToolPreset: myExtension { option1 true }\n]", emptyList()),
            )
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n    bundlePreset: myRoot {\n      auditToolPreset {}\n    }\n  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            // Find-references reports the reference site that the rename refuses to edit.
            val cursor = offsetToPosition(text, text.indexOf("auditToolPreset {}") + 1)
            val refs = fx.coordinator.computeReferences(settingsUri, cursor, includeDeclaration = true)
            refs.any { it.uri == settingsUri } shouldBe true

            val thrown = shouldThrow<ResponseErrorException> {
                fx.coordinator.computeRename(settingsUri, cursor, "corpAuditToolPreset")
            }
            thrown.responseError.message.contains("read-only") shouldBe true
        }
    }
})
