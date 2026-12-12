package xdl.lsp.manifest

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.json.Json
import java.io.File

/**
 * The decoding of [MultiverseRead]. A consumer's spec checks only what the consumer does with a decoded [Universe],
 * and `:xdl-json`'s suite checks the codec.
 */
class MultiverseReadSpec : FunSpec({

    fun file(root: File, rel: String, text: String): File =
        File(root, rel).apply { parentFile.mkdirs(); writeText(text) }

    // The path of `f`, spelled as in a universe file (`docs/specs/multiverse-manifest.md` §5). Without this function,
    // the `\` of a Windows path would start an escape in the JSON text.
    fun jsonPath(f: File): String = Json.Str(f.invariantSeparatorsPath).render().removeSurrounding("\"")

    // A content address for a label, so that a case names its universes by label and the reader still reads valid
    // addresses.
    fun addr(label: String): String = sha256Hex(label.toByteArray()).take(16)

    fun universe(root: File, label: String, json: String) =
        file(root, ".gradle/xdl/universes/${addr(label)}.json", json.trimIndent())

    fun manifest(root: File, version: Int, labels: List<String>) =
        file(
            root, ".gradle/xdl/lsp/multiverse-v$version.manifest",
            labels.joinToString("\n", postfix = "\n") { addr(it) },
        )

    fun load(root: File, warnings: MutableList<String> = mutableListOf()): Multiverse =
        MultiverseRead.load(root) { warnings += it }!!

    context("the version gate") {
        test("a universe written by an OLDER format version is DETECTED and skipped, with a re-sync hint") {
            val ws = tempdir()
            // A universe in an older shape, with no selector `role` and a member path relative to `./`.
            universe(
                ws, "old",
                """
                { "formatVersion": 1, "kind": "build-scripts",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null,
                  "selectors": [ { "kind": "config-scripts", "root": "${jsonPath(ws)}", "glob": "**/*.gradle.xdl" } ],
                  "members": [ { "documentName": "settings-bootstrap.xdls",
                    "path": "./.gradle/xdl/bootstrap/settings-bootstrap.xdls", "role": "library", "readOnly": true } ] }
                """,
            )
            manifest(ws, 1, listOf("old"))

            val warnings = mutableListOf<String>()
            load(ws, warnings).universes shouldBe emptyList()
            warnings.joinToString("\n").let {
                it shouldContain "formatVersion 1"
                it.lowercase() shouldContain "re-run"
            }
        }

        test("a stale v5 string-glob universe is skipped, never decoded to an empty glob") {
            val ws = tempdir()
            universe(
                ws, "old",
                """
                { "formatVersion": 5, "kind": "plugin-sources",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": ":lib",
                  "selectors": [ { "kind": "plugin-sources", "root": "${jsonPath(ws)}/src/main/xdl", "glob": "*.xdls", "role": "source" } ],
                  "members": [] }
                """,
            )
            manifest(ws, 1, listOf("old"))

            val warnings = mutableListOf<String>()
            load(ws, warnings).universes shouldBe emptyList()
            warnings.joinToString("\n").let {
                it shouldContain "formatVersion 5"
                it shouldContain "re-run"
            }
        }

        test("a universe written by a NEWER format version is skipped with an upgrade hint") {
            val ws = tempdir()
            universe(
                ws, "future",
                """
                { "formatVersion": ${FORMAT_VERSION + 1}, "kind": "build-scripts",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [], "members": [] }
                """,
            )
            universe(
                ws, "ok",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "build-scripts",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [], "members": [] }
                """,
            )
            manifest(ws, 1, listOf("future", "ok"))

            val warnings = mutableListOf<String>()
            load(ws, warnings).universes.map { it.kind } shouldBe listOf("build-scripts")
            warnings.joinToString("\n").let {
                it shouldContain "formatVersion ${FORMAT_VERSION + 1}"
                it.lowercase() shouldContain "upgrade"
            }
        }

        test("a universe with no formatVersion at all is skipped as malformed/pre-versioning") {
            val ws = tempdir()
            universe(
                ws, "noversion",
                """
                { "kind": "build-scripts",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [], "members": [] }
                """,
            )
            manifest(ws, 1, listOf("noversion"))

            val warnings = mutableListOf<String>()
            load(ws, warnings).universes shouldBe emptyList()
            warnings.joinToString("\n") shouldContain "no integer formatVersion"
        }

        test("a fractional formatVersion is skew, never truncated into the version this reader reads") {
            val ws = tempdir()
            universe(
                ws, "fractional",
                """
                { "formatVersion": $FORMAT_VERSION.5, "kind": "build-scripts",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [], "members": [] }
                """,
            )
            manifest(ws, 1, listOf("fractional"))

            val warnings = mutableListOf<String>()
            load(ws, warnings).universes shouldBe emptyList()
            warnings.single() shouldBe "universe '${addr("fractional")}' has no integer formatVersion " +
                "(malformed or pre-versioning); re-run `xdl-gradle-sync sync`"
        }
    }

    context("manifest resolution") {
        test("no manifest yields no multiverse at all (the consumer falls back to its own discovery)") {
            MultiverseRead.load(tempdir()) { } shouldBe null
        }

        test("the highest-versioned manifest wins") {
            val ws = tempdir()
            fun emptyUniverse(label: String, buildPath: String) = universe(
                ws, label,
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "build-scripts",
                  "build": { "path": "$buildPath", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [], "members": [] }
                """,
            )
            emptyUniverse("old", ":old")
            emptyUniverse("new", ":new")
            manifest(ws, 1, listOf("old"))
            manifest(ws, 2, listOf("new"))

            val mv = load(ws)
            mv.manifest.name shouldBe "multiverse-v2.manifest"
            mv.universes.map { it.buildPath } shouldBe listOf(":new")
            // See `Multiverse`.
            mv.entries.map { it.address } shouldBe listOf(addr("new"))
        }

        test("a malformed or missing universe file is skipped with a warning; the rest survive") {
            val ws = tempdir()
            universe(
                ws, "good",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "build-scripts",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [], "members": [] }
                """,
            )
            file(ws, ".gradle/xdl/universes/${addr("broken")}.json", "{ this is not json")
            manifest(ws, 1, listOf("good", "broken", "absent"))

            val warnings = mutableListOf<String>()
            load(ws, warnings).entries.map { it.address to it.universe.buildPath } shouldBe listOf(addr("good") to ":")
            warnings.joinToString("\n").let {
                it shouldContain addr("broken")
                it shouldContain addr("absent")
            }
        }
    }

    context("faithful decode") {
        test("a full v9 universe decodes every field, including the optionals") {
            val ws = tempdir()
            universe(
                ws, "bs",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "build-scripts",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": ":lib",
                  "selectors": [
                    { "kind": "config-scripts", "root": "${jsonPath(ws)}", "glob": ["**/*.gradle.xdl"], "role": "config",
                      "paths": ["${jsonPath(ws)}/settings.gradle.xdl", "${jsonPath(ws)}/sub/build.gradle.xdl"] },
                    { "kind": "config-scripts", "root": "${jsonPath(ws)}", "glob": ["settings.gradle.xdl"], "role": "defaults",
                      "layer": "settings" },
                    { "kind": "plugin-sources", "root": "${jsonPath(ws)}/build-logic/src/main/xdl", "glob": ["*.xdls", "*.xdl"],
                      "role": "library", "owningBuildPath": ":build-logic", "owningProjectPath": ":" }
                  ],
                  "members": [
                    { "documentName": "settings-bootstrap.xdls", "path": "${jsonPath(ws)}/.gradle/xdl/bootstrap/settings-bootstrap.xdls",
                      "role": "library", "readOnly": true, "owner": "gradle-bootstrap" },
                    { "documentName": "vendor.jar!META-INF/xdl/vendor.xdl", "path": "${jsonPath(ws)}/.gradle/xdl/derived/vendor.xdl",
                      "role": "library", "readOnly": true, "owner": null, "buildPath": ":inc", "projectPath": ":lib",
                      "kind": "descriptor", "pluginId": "vendor" }
                  ],
                  "pluginDefaults": [
                    { "pluginId": "com.example.conv", "defaults": "defaults {\n  app { name \"x\" }\n}",
                      "dependsOn": [ "com.example.base" ] }
                  ] }
                """,
            )
            manifest(ws, 1, listOf("bs"))

            val warnings = mutableListOf<String>()
            val entry = load(ws, warnings).entries.single()
            warnings shouldBe emptyList()

            entry.address shouldBe addr("bs")
            val u = entry.universe
            u.kind shouldBe KIND_BUILD_SCRIPTS
            u.buildPath shouldBe ":"
            u.buildRootDir shouldBe ws
            u.projectPath shouldBe ":lib"

            u.selectors shouldContainExactly listOf(
                Selector(
                    SELECTOR_CONFIG_SCRIPTS, ws, listOf("**/*.gradle.xdl"), ROLE_CONFIG,
                    paths = listOf(File(ws, "settings.gradle.xdl"), File(ws, "sub/build.gradle.xdl")),
                ),
                Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf(SETTINGS_FILE), ROLE_DEFAULTS, layer = LAYER_SETTINGS),
                Selector(
                    SELECTOR_PLUGIN_SOURCES, File(ws, "build-logic/src/main/xdl"), listOf("*.xdls", "*.xdl"), ROLE_LIBRARY,
                    owningBuildPath = ":build-logic", owningProjectPath = ":",
                ),
            )

            u.members shouldContainExactly listOf(
                Member(
                    documentName = "settings-bootstrap.xdls",
                    path = File(ws, ".gradle/xdl/bootstrap/settings-bootstrap.xdls"),
                    role = ROLE_LIBRARY, readOnly = true, owner = BOOTSTRAP_OWNER,
                    owningBuildPath = null, owningProjectPath = null,
                ),
                Member(
                    documentName = "vendor.jar!META-INF/xdl/vendor.xdl",
                    path = File(ws, ".gradle/xdl/derived/vendor.xdl"),
                    role = ROLE_LIBRARY, readOnly = true, owner = null,
                    owningBuildPath = ":inc", owningProjectPath = ":lib",
                    kind = MEMBER_KIND_DESCRIPTOR, pluginId = "vendor",
                ),
            )

            u.pluginDefaults shouldContainExactly listOf(
                PluginDefault("com.example.conv", "defaults {\n  app { name \"x\" }\n}", listOf("com.example.base")),
            )
        }

        test("an absent member 'kind' defaults to schema; absent pluginDefaults decodes to an empty list") {
            val ws = tempdir()
            universe(
                ws, "ss",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "plugin-sources",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [],
                  "members": [ { "documentName": "widget.xdls", "path": "${jsonPath(ws)}/widget.xdls",
                    "role": "source", "readOnly": false, "owner": null } ] }
                """,
            )
            manifest(ws, 1, listOf("ss"))

            val u = load(ws).universes.single()
            u.members.single().kind shouldBe MEMBER_KIND_SCHEMA
            u.members.single().pluginId shouldBe null
            u.pluginDefaults shouldBe emptyList()
        }
    }

    context("structural failures skip the whole universe") {
        test("a selector whose 'glob' is not an array is reported malformed, never silently empty") {
            val ws = tempdir()
            universe(
                ws, "bad",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "plugin-sources",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": ":lib",
                  "selectors": [ { "kind": "plugin-sources", "root": "${jsonPath(ws)}/src/main/xdl", "glob": "*.xdls", "role": "source" } ],
                  "members": [] }
                """,
            )
            manifest(ws, 1, listOf("bad"))

            val warnings = mutableListOf<String>()
            load(ws, warnings).universes shouldBe emptyList()
            warnings.joinToString("\n").let {
                it shouldContain "malformed"
                it shouldContain "glob"
            }
        }

        test("a selector missing 'role' skips the WHOLE universe (a v9 writer always emits it)") {
            val ws = tempdir()
            universe(
                ws, "bs",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "build-scripts",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null,
                  "selectors": [ { "kind": "config-scripts", "root": "${jsonPath(ws)}", "glob": ["**/*.gradle.xdl"] } ],
                  "members": [] }
                """,
            )
            manifest(ws, 1, listOf("bs"))

            val warnings = mutableListOf<String>()
            load(ws, warnings).universes shouldBe emptyList()
            warnings.joinToString("\n") shouldContain "selector missing 'role'"
        }

        test("missing 'kind' / 'build.path' / 'build.rootDir' each skip the whole universe") {
            val ws = tempdir()
            universe(
                ws, "noKind",
                """
                { "formatVersion": $FORMAT_VERSION, "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [], "members": [] }
                """,
            )
            universe(
                ws, "noBuildPath",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "build-scripts", "build": { "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [], "members": [] }
                """,
            )
            universe(
                ws, "noRootDir",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "build-scripts", "build": { "path": ":" },
                  "project": null, "selectors": [], "members": [] }
                """,
            )
            manifest(ws, 1, listOf("noKind", "noBuildPath", "noRootDir"))

            val warnings = mutableListOf<String>()
            load(ws, warnings).universes shouldBe emptyList()
            warnings.joinToString("\n").let {
                it shouldContain "missing 'kind'"
                it shouldContain "missing 'build.path'"
                it shouldContain "missing 'build.rootDir'"
            }
        }
    }

    context("per-element drops keep the universe") {
        test("a member missing 'readOnly' is dropped with a warning; the sibling still loads") {
            val ws = tempdir()
            universe(
                ws, "ss",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "plugin-sources",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [],
                  "members": [
                    { "documentName": "good.xdls", "path": "${jsonPath(ws)}/good.xdls", "role": "library", "readOnly": true },
                    { "documentName": "bad.xdls", "path": "${jsonPath(ws)}/bad.xdls", "role": "library" }
                  ] }
                """,
            )
            manifest(ws, 1, listOf("ss"))

            val warnings = mutableListOf<String>()
            val u = load(ws, warnings).universes.single()
            u.members.map { it.documentName } shouldBe listOf("good.xdls")
            warnings.joinToString("\n").let {
                it shouldContain addr("ss")
                it shouldContain "readOnly"
                it shouldContain File(ws, "bad.xdls").invariantSeparatorsPath
            }
        }

        test("a member missing 'documentName' / 'path' / 'role' is dropped, not fatal to the universe") {
            val ws = tempdir()
            universe(
                ws, "ss",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "plugin-sources",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [],
                  "members": [
                    { "path": "${jsonPath(ws)}/noname.xdls", "role": "library", "readOnly": true },
                    { "documentName": "nopath.xdls", "role": "library", "readOnly": true },
                    { "documentName": "norole.xdls", "path": "${jsonPath(ws)}/norole.xdls", "readOnly": true },
                    { "documentName": "good.xdls", "path": "${jsonPath(ws)}/good.xdls", "role": "library", "readOnly": true }
                  ] }
                """,
            )
            manifest(ws, 1, listOf("ss"))

            val warnings = mutableListOf<String>()
            val u = load(ws, warnings).universes.single()
            u.members.map { it.documentName } shouldBe listOf("good.xdls")
            warnings.joinToString("\n").let {
                it shouldContain "missing 'documentName'"
                it shouldContain "missing 'path'"
                it shouldContain "missing 'role'"
            }
        }

        test("a descriptor member missing 'pluginId' is dropped with a warning; the sibling still loads") {
            val ws = tempdir()
            universe(
                ws, "ss",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "plugin-sources",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [],
                  "members": [
                    { "documentName": "settings-bootstrap.xdls", "path": "${jsonPath(ws)}/bootstrap.xdls",
                      "role": "library", "readOnly": true },
                    { "documentName": "vendor.jar!META-INF/xdl/vendor.xdl", "path": "${jsonPath(ws)}/vendor.xdl",
                      "role": "library", "readOnly": true, "kind": "descriptor" }
                  ] }
                """,
            )
            manifest(ws, 1, listOf("ss"))

            val warnings = mutableListOf<String>()
            val u = load(ws, warnings).universes.single()
            u.members.map { it.documentName } shouldBe listOf("settings-bootstrap.xdls")
            warnings.joinToString("\n").let {
                it shouldContain "pluginId"
                it shouldContain File(ws, "vendor.xdl").invariantSeparatorsPath
            }
        }

        test("the MODEL refuses the combo the decoder drops: a descriptor member with no pluginId") {
            // See `Member`.
            val e = shouldThrow<IllegalArgumentException> {
                Member(
                    documentName = "vendor.jar!META-INF/xdl/vendor.xdl", path = File("/x/vendor.xdl"),
                    role = ROLE_LIBRARY, readOnly = true, owner = null,
                    owningBuildPath = null, owningProjectPath = null,
                    kind = MEMBER_KIND_DESCRIPTOR, pluginId = null,
                )
            }
            e.message shouldContain "requires a pluginId"
        }

        test("a pluginDefaults entry missing 'pluginId' is dropped with a warning, never silently") {
            val ws = tempdir()
            universe(
                ws, "bs",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "build-scripts",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [], "members": [],
                  "pluginDefaults": [
                    { "defaults": "defaults {\n}", "dependsOn": [] },
                    { "pluginId": "com.example.ok", "defaults": "defaults {\n}", "dependsOn": [] }
                  ] }
                """,
            )
            manifest(ws, 1, listOf("bs"))

            val warnings = mutableListOf<String>()
            val u = load(ws, warnings).universes.single()
            u.pluginDefaults.map { it.pluginId } shouldBe listOf("com.example.ok")
            warnings.joinToString("\n") shouldContain "pluginDefaults entry #0 is missing 'pluginId'"
        }

        test("a pluginDefaults entry with a traversal/illegal plugin id is dropped; a valid one loads") {
            val ws = tempdir()
            // Ids that would name a file outside a consumer's directory, or that break the plugin-id grammar, beside
            // one valid id; see `PLUGIN_ID` in `MultiverseRead.kt`.
            universe(
                ws, "bs",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "build-scripts",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [], "members": [],
                  "pluginDefaults": [
                    { "pluginId": "../../../../home/victim/.bashrc", "defaults": "defaults {\n}", "dependsOn": [] },
                    { "pluginId": "evil/../x", "defaults": "defaults {\n}", "dependsOn": [] },
                    { "pluginId": "has space", "defaults": "defaults {\n}", "dependsOn": [] },
                    { "pluginId": "a..b", "defaults": "defaults {\n}", "dependsOn": [] },
                    { "pluginId": "", "defaults": "defaults {\n}", "dependsOn": [] },
                    { "pluginId": "com.example.ok", "defaults": "defaults {\n}", "dependsOn": [] }
                  ] }
                """,
            )
            manifest(ws, 1, listOf("bs"))

            val warnings = mutableListOf<String>()
            val u = load(ws, warnings).universes.single()
            u.pluginDefaults.map { it.pluginId } shouldBe listOf("com.example.ok")
            warnings.joinToString("\n").lowercase() shouldContain "plugin id"
        }
    }

    context("role semantics stay consumer-side") {
        test("a defaults selector with no 'layer' decodes (null) — the role rule is the consumer's, not the format's") {
            val ws = tempdir()
            universe(
                ws, "bs",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "build-scripts",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null,
                  "selectors": [
                    { "kind": "config-scripts", "root": "${jsonPath(ws)}", "glob": ["settings.gradle.xdl"], "role": "defaults" }
                  ],
                  "members": [] }
                """,
            )
            manifest(ws, 1, listOf("bs"))

            val warnings = mutableListOf<String>()
            val u = load(ws, warnings).universes.single()
            warnings shouldBe emptyList()
            u.selectors.single().layer shouldBe null
        }
    }

    context("path containment") {
        // Universe files with paths that escape the build tree, and manifest lines that are not content addresses,
        // as an attacker crafts them. The rules are at `PathContainment` and `MultiverseRead.entriesFrom`.

        test("a manifest address that is not a 16-char content address is skipped with a warning") {
            val ws = tempdir()
            // A valid universe outside the universes directory, which only an address with `..` reaches.
            file(
                ws, "evil.json",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "build-scripts",
                  "build": { "path": ":evil", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [], "members": [] }
                """.trimIndent(),
            )
            universe(
                ws, "ok",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "build-scripts",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [], "members": [] }
                """,
            )
            // From `<ws>/.gradle/xdl/universes`, three `..` reach `<ws>/evil.json`.
            file(
                ws, ".gradle/xdl/lsp/multiverse-v1.manifest",
                listOf("../../../evil", addr("ok")).joinToString("\n", postfix = "\n"),
            )

            val warnings = mutableListOf<String>()
            load(ws, warnings).universes.map { it.buildPath } shouldBe listOf(":")
            warnings.joinToString("\n").let {
                it shouldContain "../../../evil"
                it.lowercase() shouldContain "content address"
            }
        }

        test("a member whose path is absolute-outside or `..`-escapes the build tree is dropped") {
            val ws = tempdir()
            universe(
                ws, "ss",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "plugin-sources",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null, "selectors": [],
                  "members": [
                    { "documentName": "id_rsa", "path": "/home/victim/.ssh/id_rsa",
                      "role": "library", "readOnly": true },
                    { "documentName": "escape.xdls", "path": "${jsonPath(ws)}/../../../../etc/passwd",
                      "role": "library", "readOnly": true },
                    { "documentName": "good.xdls", "path": "${jsonPath(ws)}/good.xdls",
                      "role": "library", "readOnly": true }
                  ] }
                """,
            )
            manifest(ws, 1, listOf("ss"))

            val warnings = mutableListOf<String>()
            val u = load(ws, warnings).universes.single()
            u.members.map { it.documentName } shouldBe listOf("good.xdls")
            warnings.joinToString("\n").let {
                it shouldContain "id_rsa"
                it shouldContain "passwd"
                it.lowercase() shouldContain "build tree"
            }
        }

        test("a selector whose root escapes the build tree is dropped; in-tree selectors load") {
            val ws = tempdir()
            universe(
                ws, "bs",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "build-scripts",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null,
                  "selectors": [
                    { "kind": "plugin-sources", "root": "/etc", "glob": ["*.xdls"], "role": "source" },
                    { "kind": "config-scripts", "root": "${jsonPath(ws)}", "glob": ["**/*.gradle.xdl"], "role": "config" }
                  ],
                  "members": [] }
                """,
            )
            manifest(ws, 1, listOf("bs"))

            val warnings = mutableListOf<String>()
            val u = load(ws, warnings).universes.single()
            u.selectors.map { it.root } shouldBe listOf(File(ws.path))
            warnings.joinToString("\n").let {
                it shouldContain "/etc"
                it.lowercase() shouldContain "build tree"
            }
        }

        test("in-tree member paths and selector roots load with no warning (no false positive)") {
            val ws = tempdir()
            universe(
                ws, "ss",
                """
                { "formatVersion": $FORMAT_VERSION, "kind": "plugin-sources",
                  "build": { "path": ":", "rootDir": "${jsonPath(ws)}" },
                  "project": null,
                  "selectors": [
                    { "kind": "plugin-sources", "root": "${jsonPath(ws)}/src/main/xdl", "glob": ["*.xdls"], "role": "source" }
                  ],
                  "members": [
                    { "documentName": "abs.xdls", "path": "${jsonPath(ws)}/sub/abs.xdls", "role": "library", "readOnly": true },
                    { "documentName": "rel.xdls", "path": "sub/rel.xdls", "role": "library", "readOnly": true }
                  ] }
                """,
            )
            manifest(ws, 1, listOf("ss"))

            val warnings = mutableListOf<String>()
            val u = load(ws, warnings).universes.single()
            warnings shouldBe emptyList()
            u.members.map { it.documentName } shouldBe listOf("abs.xdls", "rel.xdls")
            u.members.single { it.documentName == "abs.xdls" }.path shouldBe File(ws, "sub/abs.xdls")
            u.selectors.single().root shouldBe File(ws, "src/main/xdl")
        }
    }
})
