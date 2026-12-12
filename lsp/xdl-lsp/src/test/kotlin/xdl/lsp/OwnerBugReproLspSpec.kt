package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.Range
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.eval.DiagnosticCodes
import xdl.lsp.support.buildManifest
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf
import xdl.lsp.support.writeSchemaFiles
import java.io.File

/**
 * The defaults of two applied plugins that put different values at one key of a `[String: [String]]` map, through the
 * coordinator. When neither plugin depends on the other, the composition poisons the cell. The server then publishes
 * the warning of the conflict and the located error of a configuration that reaches the cell.
 */
class OwnerBugReproLspSpec : FunSpec({

    val schema = """
        root Settings {
          settings {
            defaults: [default]?
            plugins: [String]?
          }
        }
        root T {
          t {
            map: [String: [String]]
          }
        }
    """.trimIndent() + "\n"

    /** A stand-in for the Gradle bootstrap schema; see [xdl.lsp.support.writeSchemaFiles]. */
    val bootstrap = """
        root PluginDescriptor {
          plugin {
            defaults: [default]?
            plugins: [String]?
          }
        }
    """.trimIndent() + "\n"

    fun fixtureWithSchema() = fixtureWithSchema(schema, bootstrap = bootstrap)

    fun pluginPutting(id: String, value: String, dependsOn: List<String> = emptyList()) =
        PluginDefault(id, "defaults [\n  t { map { put [\"foo\": [\"$value\"]] } }\n]", dependsOn)

    fun latestDiags(fx: xdl.lsp.support.CoordinatorFixture, uri: String) = fx.client.published[uri]?.lastOrNull() ?: emptyList()

    // region Expected ranges of the re-anchor tests
    // The ranges that the tests of the context "the conflict warning re-anchors on the settings host" expect, read
    // from a parse of the text that a test asserts against, and not counted by hand.

    /** The range of the property [name] of the only body of [text]. */
    fun propertyRange(text: String, name: String): Range {
        val parsed = DataParser.parse("scratch", text) as DataParseResult.Valid
        val prop = parsed.file.bodies.first().properties.first { it.name.name == name }
        return Range(offsetToPosition(text, prop.loc), offsetToPosition(text, prop.endLoc))
    }

    /** The range of the head of the first body of [text], where the warning goes when the host has no `plugins`. */
    fun headRange(text: String): Range {
        val parsed = DataParser.parse("scratch", text) as DataParseResult.Valid
        val head = parsed.file.bodies.first().simpleName!!
        return Range(offsetToPosition(text, head.loc), offsetToPosition(text, head.endLoc))
    }
    // endregion

    test("wire-fallback: two incomparable plugins conflicting on the SAME map key poison the cell — reaching config errors") {
        val (fx, ws) = fixtureWithSchema(schema, listOf(pluginPutting("com.example.a", "bar"), pluginPutting("com.example.b", "baz")), bootstrap = bootstrap)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settingsUri, "settings {\n}\n")
        fx.open(appUri, "t {\n}\n")
        fx.awaitIdle()

        println("=== app diagnostics === " + latestDiags(fx, appUri).map { Diagnostics.messageText(it) })
        println("=== settings diagnostics === " + latestDiags(fx, settingsUri).map { Diagnostics.messageText(it) })

        val appHasConflict = latestDiags(fx, appUri).any {
            Diagnostics.messageText(it).contains("conflicting defaults for property 'map'")
        }
        val anyoneHasWarning = fx.client.published.values.flatten().flatten().any {
            Diagnostics.messageText(it).contains("conflicting defaults for property 'map'")
        }

        check(appHasConflict) { "expected the reaching config to show a conflict error; got ${latestDiags(fx, appUri)}" }
        check(anyoneHasWarning) { "expected the W-class warning to surface SOMEWHERE; nothing published it" }
    }

    test("live sources, SAME plugin-sources project (S1): two sibling descriptors conflicting on the same map key") {
        val ws = tempdir().realpathed()
        val fx = xdl.lsp.support.CoordinatorFixture()
        val schemaFile = writeSchemaFiles(ws, schema, bootstrap)

        val schemasDir = File(ws, "build-logic/src/main/xdl").apply { mkdirs() }
        File(schemasDir, "com.example.a.xdl").writeText(
            "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"bar\"]] } }\n  ]\n}\n",
        )
        File(schemasDir, "com.example.b.xdl").writeText(
            "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"baz\"]] } }\n  ]\n}\n",
        )

        fx.coordinator.commitManifests(
            "gradle",
            listOf(
                buildManifest(
                    ws, schemaFile,
                    listOf(pluginPutting("com.example.a", "bar"), pluginPutting("com.example.b", "baz")),
                ),
                ContextManifest(
                    id = "schemas:build-logic", displayName = "schemas:build-logic", kind = "schemaSources",
                    selectors = listOf(FileSelector.SchemaSources(schemasDir.toPath(), listOf("*.xdls", "*.xdl"))),
                ),
            ),
        )
        fx.awaitIdle()

        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settingsUri, "settings {\n}\n")
        fx.open(appUri, "t {\n}\n")
        fx.awaitIdle()

        println("=== [S1 live] app diagnostics === " + latestDiags(fx, appUri).map { Diagnostics.messageText(it) })
        println("=== [S1 live] settings diagnostics === " + latestDiags(fx, settingsUri).map { Diagnostics.messageText(it) })

        val appHasConflict = latestDiags(fx, appUri).any {
            Diagnostics.messageText(it).contains("conflicting defaults for property 'map'")
        }
        check(appHasConflict) { "expected the reaching config to show a conflict error; got ${latestDiags(fx, appUri)}" }
    }

    test("live sources, TWO SEPARATE plugin-sources projects: two independent build-logic plugins conflicting on the same map key") {
        val ws = tempdir().realpathed()
        val fx = xdl.lsp.support.CoordinatorFixture()
        val schemaFile = writeSchemaFiles(ws, schema, bootstrap)

        val dirA = File(ws, "plugin-a/src/main/xdl").apply { mkdirs() }
        File(dirA, "com.example.a.xdl").writeText(
            "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"bar\"]] } }\n  ]\n}\n",
        )
        val dirB = File(ws, "plugin-b/src/main/xdl").apply { mkdirs() }
        File(dirB, "com.example.b.xdl").writeText(
            "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"baz\"]] } }\n  ]\n}\n",
        )

        fx.coordinator.commitManifests(
            "gradle",
            listOf(
                buildManifest(
                    ws, schemaFile,
                    listOf(pluginPutting("com.example.a", "bar"), pluginPutting("com.example.b", "baz")),
                ),
                ContextManifest(
                    id = "schemas:plugin-a", displayName = "schemas:plugin-a", kind = "schemaSources",
                    selectors = listOf(FileSelector.SchemaSources(dirA.toPath(), listOf("*.xdls", "*.xdl"))),
                ),
                ContextManifest(
                    id = "schemas:plugin-b", displayName = "schemas:plugin-b", kind = "schemaSources",
                    selectors = listOf(FileSelector.SchemaSources(dirB.toPath(), listOf("*.xdls", "*.xdl"))),
                ),
            ),
        )
        fx.awaitIdle()

        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settingsUri, "settings {\n}\n")
        fx.open(appUri, "t {\n}\n")
        fx.awaitIdle()

        println("=== [2-projects live] app diagnostics === " + latestDiags(fx, appUri).map { Diagnostics.messageText(it) })
        println("=== [2-projects live] settings diagnostics === " + latestDiags(fx, settingsUri).map { Diagnostics.messageText(it) })

        val appHasConflict = latestDiags(fx, appUri).any {
            Diagnostics.messageText(it).contains("conflicting defaults for property 'map'")
        }
        check(appHasConflict) { "expected the reaching config to show a conflict error; got ${latestDiags(fx, appUri)}" }
    }

    test("blank wire + unresolvable live source for BOTH plugins: contributes NOTHING, silently") {
        // A gap on the side of the producer. The text of `pluginDefaults[].defaults` in the manifest is blank, and no
        // plugin-sources context holds the plugin's `<plugin-id>.xdl`. The plugin then contributes nothing, and no
        // error is published (see `pluginContributions` in `Coordinator.kt`).
        val (fx, ws) = fixtureWithSchema(
            schema,
            listOf(PluginDefault("com.example.a", "", emptyList()), PluginDefault("com.example.b", "", emptyList())),
            bootstrap = bootstrap,
        )
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "t {\n}\n")
        fx.awaitIdle()

        println("=== [blank wire both] app diagnostics === " + latestDiags(fx, appUri).map { Diagnostics.messageText(it) })
        val def = fx.coordinator.getEffectiveDefinition(appUri)
        println("=== [blank wire both] effective def === " + (def?.let { xdl.eval.EffectiveDefinitionDumper.dump(it) }))
    }

    test("docs opened BEFORE the manifest lands (fallback context first, then a fresh sync commits)") {
        val ws = tempdir().realpathed()
        val fx = xdl.lsp.support.CoordinatorFixture()
        val schemaFile = writeSchemaFiles(ws, schema, bootstrap)

        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        // Both configurations open while there is no manifest, in the fallback context.
        fx.open(settingsUri, "settings {\n}\n")
        fx.open(appUri, "t {\n}\n")
        fx.awaitIdle()

        println("=== [pre-sync] app diagnostics === " + latestDiags(fx, appUri).map { Diagnostics.messageText(it) })

        // A sync commits the manifest that carries both plugins.
        fx.coordinator.commitManifests(
            "gradle",
            listOf(buildManifest(ws, schemaFile, listOf(pluginPutting("com.example.a", "bar"), pluginPutting("com.example.b", "baz")))),
        )
        fx.awaitIdle()

        println("=== [post-sync] app diagnostics === " + latestDiags(fx, appUri).map { Diagnostics.messageText(it) })
        println("=== [post-sync] settings diagnostics === " + latestDiags(fx, settingsUri).map { Diagnostics.messageText(it) })

        val appHasConflict = latestDiags(fx, appUri).any {
            Diagnostics.messageText(it).contains("conflicting defaults for property 'map'")
        }
        check(appHasConflict) { "expected the reaching config to show a conflict error after the fresh sync; got ${latestDiags(fx, appUri)}" }
    }

    test("roster missing one plugin (producer-side gap simulation): manifest carries only A — no conflict, A's value wins silently") {
        val (fx, ws) = fixtureWithSchema(schema, listOf(pluginPutting("com.example.a", "bar")), bootstrap = bootstrap)
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "t {\n}\n")
        fx.awaitIdle()

        println("=== [roster missing B] app diagnostics === " + latestDiags(fx, appUri).map { Diagnostics.messageText(it) })
        val def = fx.coordinator.getEffectiveDefinition(appUri)
        println("=== [roster missing B] effective def === " + (def?.let { xdl.eval.EffectiveDefinitionDumper.dump(it) }))
    }

    test("dependsOn stale authority: A declares dependsOn=[B] making the pair comparable — no conflict expected (control)") {
        val (fx, ws) = fixtureWithSchema(
            schema,
            listOf(
                pluginPutting("com.example.a", "bar", dependsOn = listOf("com.example.b")),
                pluginPutting("com.example.b", "baz"),
            ),
            bootstrap = bootstrap,
        )
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "t {\n}\n")
        fx.awaitIdle()

        println("=== [dependsOn] app diagnostics === " + latestDiags(fx, appUri).map { Diagnostics.messageText(it) })

        // No plugin has a source in the workspace, as for two binary plugins, so the `dependsOn` of the manifest is
        // the only order of the two.
        val appHasConflict = latestDiags(fx, appUri).any {
            Diagnostics.messageText(it).contains("conflicting defaults for property 'map'")
        }
        check(!appHasConflict) {
            "expected NO conflict — wire dependsOn is the only signal for a wire-only (binary) plugin " +
                "pair; got ${latestDiags(fx, appUri)}"
        }
    }

    context("the authority of a live-resolved plugin") {
        // The authority order of a plugin whose descriptor the server reads from its source comes from the descriptor's
        // `plugins [ … ]` (`docs/specs/presets-spec.md` §15.1), and not from the `dependsOn` of the manifest. The
        // sync wrote the manifest, and an edit of the descriptor after the sync changes the declaration.

        test(
            "HEADLINE: live descriptors declare NOTHING but the wire carries a stale dependsOn edge — " +
                "the conflict must still surface (pre-fix: wire-comparable silently suppressed it)",
        ) {
            val ws = tempdir().realpathed()
            val fx = xdl.lsp.support.CoordinatorFixture()
            val schemaFile = writeSchemaFiles(ws, schema, bootstrap)

            val dirA = File(ws, "plugin-a/src/main/xdl").apply { mkdirs() }
            File(dirA, "com.example.a.xdl").writeText(
                "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"bar\"]] } }\n  ]\n}\n",
            )
            val dirB = File(ws, "plugin-b/src/main/xdl").apply { mkdirs() }
            File(dirB, "com.example.b.xdl").writeText(
                "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"baz\"]] } }\n  ]\n}\n",
            )

            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    // The manifest says that A depends on B, and neither descriptor declares `plugins [ … ]`. Read
                    // from the descriptors, neither plugin depends on the other, and the conflict poisons the cell.
                    buildManifest(
                        ws, schemaFile,
                        listOf(
                            pluginPutting("com.example.a", "bar", dependsOn = listOf("com.example.b")),
                            pluginPutting("com.example.b", "baz"),
                        ),
                    ),
                    ContextManifest(
                        id = "schemas:plugin-a", displayName = "schemas:plugin-a", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(dirA.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                    ContextManifest(
                        id = "schemas:plugin-b", displayName = "schemas:plugin-b", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(dirB.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                ),
            )
            fx.awaitIdle()

            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "t {\n}\n")
            fx.awaitIdle()

            println("=== [HEADLINE stale-wire] app diagnostics === " + latestDiags(fx, appUri).map { Diagnostics.messageText(it) })

            val appHasConflict = latestDiags(fx, appUri).any {
                Diagnostics.messageText(it).contains("conflicting defaults for property 'map'")
            }
            check(appHasConflict) {
                "expected the reaching config to show a conflict error even though the WIRE dependsOn " +
                    "made A/B comparable — the live descriptors declare no `plugins [ … ]` at all, so " +
                    "authority must be derived live, not from the stale wire snapshot; got " +
                    latestDiags(fx, appUri)
            }
        }

        test("reverse: wire is incomparable but live A declares B — comparable, no conflict, A's value wins (dependent outranks dependency)") {
            val ws = tempdir().realpathed()
            val fx = xdl.lsp.support.CoordinatorFixture()
            val schemaFile = writeSchemaFiles(ws, schema, bootstrap)

            val dirA = File(ws, "plugin-a/src/main/xdl").apply { mkdirs() }
            File(dirA, "com.example.a.xdl").writeText(
                "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"bar\"]] } }\n  ]\n  plugins [\"com.example.b\"]\n}\n",
            )
            val dirB = File(ws, "plugin-b/src/main/xdl").apply { mkdirs() }
            File(dirB, "com.example.b.xdl").writeText(
                "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"baz\"]] } }\n  ]\n}\n",
            )

            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    // The manifest has no `dependsOn` for either plugin, and only A's descriptor declares that A
                    // depends on B.
                    buildManifest(ws, schemaFile, listOf(pluginPutting("com.example.a", "bar"), pluginPutting("com.example.b", "baz"))),
                    ContextManifest(
                        id = "schemas:plugin-a", displayName = "schemas:plugin-a", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(dirA.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                    ContextManifest(
                        id = "schemas:plugin-b", displayName = "schemas:plugin-b", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(dirB.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                ),
            )
            fx.awaitIdle()

            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "t {\n}\n")
            fx.awaitIdle()

            val diags = latestDiags(fx, appUri)
            println("=== [reverse] app diagnostics === " + diags.map { Diagnostics.messageText(it) })
            val def = fx.coordinator.getEffectiveDefinition(appUri)
            val dump = def?.let { xdl.eval.EffectiveDefinitionDumper.dump(it) }
            println("=== [reverse] effective def === $dump")

            val appHasConflict = diags.any { Diagnostics.messageText(it).contains("conflicting defaults for property 'map'") }
            check(!appHasConflict) {
                "expected NO conflict — A's live `plugins [ … ]` declares B, making the pair comparable; got $diags"
            }
            check(dump != null && dump.contains("\"bar\"")) {
                "expected A's value ('bar') to win — A is the DEPENDENT (declares B), so it outranks the " +
                    "dependency; got $dump"
            }
            check(!dump.contains("\"baz\"")) {
                "did not expect B's (dominated) value 'baz' to survive the fold; got $dump"
            }
        }

        test("mixed: A has a live source declaring nothing; B is wire-only (binary) with dependsOn=[A] — B's wire edge still orders it above A") {
            val ws = tempdir().realpathed()
            val fx = xdl.lsp.support.CoordinatorFixture()
            val schemaFile = writeSchemaFiles(ws, schema, bootstrap)

            val dirA = File(ws, "plugin-a/src/main/xdl").apply { mkdirs() }
            File(dirA, "com.example.a.xdl").writeText(
                "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"aWins\"]] } }\n  ]\n}\n",
            )
            // No plugin-sources context holds B, as for a binary plugin, so the server reads its text and its
            // `dependsOn` from the manifest.

            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    buildManifest(
                        ws, schemaFile,
                        listOf(
                            pluginPutting("com.example.a", "aWins"),
                            pluginPutting("com.example.b", "bWins", dependsOn = listOf("com.example.a")),
                        ),
                    ),
                    ContextManifest(
                        id = "schemas:plugin-a", displayName = "schemas:plugin-a", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(dirA.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                ),
            )
            fx.awaitIdle()

            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "t {\n}\n")
            fx.awaitIdle()

            val diags = latestDiags(fx, appUri)
            println("=== [mixed] app diagnostics === " + diags.map { Diagnostics.messageText(it) })
            val def = fx.coordinator.getEffectiveDefinition(appUri)
            val dump = def?.let { xdl.eval.EffectiveDefinitionDumper.dump(it) }
            println("=== [mixed] effective def === $dump")

            val appHasConflict = diags.any { Diagnostics.messageText(it).contains("conflicting defaults for property 'map'") }
            check(!appHasConflict) { "expected NO conflict — B's wire dependsOn=[A] still orders the pair; got $diags" }
            check(dump != null && dump.contains("\"bWins\"")) {
                "expected B's value to win — B's WIRE dependsOn=[A] orders it above A (A has no live " +
                    "declaration to override that with); got $dump"
            }
            check(!dump.contains("\"aWins\"")) {
                "did not expect A's (dominated) value 'aWins' to survive the fold; got $dump"
            }
        }

        test("staleness: a live/wire disagreement warns once per manifest generation, and a resync re-arms it") {
            val ws = tempdir().realpathed()
            val fx = xdl.lsp.support.CoordinatorFixture()
            val schemaFile = writeSchemaFiles(ws, schema, bootstrap)

            val dirA = File(ws, "plugin-a/src/main/xdl").apply { mkdirs() }
            File(dirA, "com.example.a.xdl").writeText(
                "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"bar\"]] } }\n  ]\n  plugins [\"com.example.b\"]\n}\n",
            )
            val dirB = File(ws, "plugin-b/src/main/xdl").apply { mkdirs() }
            File(dirB, "com.example.b.xdl").writeText(
                "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"bar\"]] } }\n  ]\n}\n",
            )

            // Both plugins put the same value, `bar`, so that no conflict warning comes with the warning of the
            // disagreement. The manifest has no `dependsOn`, and A's descriptor declares `plugins [ … ]`.
            fun manifests() = listOf(
                buildManifest(ws, schemaFile, listOf(pluginPutting("com.example.a", "bar"), pluginPutting("com.example.b", "bar"))),
                ContextManifest(
                    id = "schemas:plugin-a", displayName = "schemas:plugin-a", kind = "schemaSources",
                    selectors = listOf(FileSelector.SchemaSources(dirA.toPath(), listOf("*.xdls", "*.xdl"))),
                ),
                ContextManifest(
                    id = "schemas:plugin-b", displayName = "schemas:plugin-b", kind = "schemaSources",
                    selectors = listOf(FileSelector.SchemaSources(dirB.toPath(), listOf("*.xdls", "*.xdl"))),
                ),
            )

            fx.coordinator.commitManifests("gradle", manifests())
            fx.awaitIdle()

            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "t {\n}\n")
            fx.awaitIdle()

            fun staleWarnings() = fx.client.warnings().filter { it.contains("roster and implication set may be stale") }
            check(staleWarnings().size == 1) { "expected exactly one staleness warning; got ${staleWarnings()}" }
            check(staleWarnings().first().contains("com.example.a")) {
                "expected the warning to name the disagreeing plugin com.example.a; got ${staleWarnings()}"
            }

            // Another evaluation of the configuration, in the same generation of the manifest, gives no second warning.
            fx.change(appUri, "t {\n}\n\n", 2)
            fx.awaitIdle()
            check(staleWarnings().size == 1) {
                "expected still exactly one staleness warning within the same manifest generation; got ${staleWarnings()}"
            }

            // Neither does a second computation of the resolution, after an event on a descriptor drops the context's
            // memo of defaults. The warning comes once per sync, and not once per computation.
            val descriptorA = uriOf(File(dirA, "com.example.a.xdl"))
            fun touchDescriptor() {
                fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(descriptorA, FileChangeType.Changed)))
                fx.awaitIdle()
            }
            touchDescriptor()
            check(staleWarnings().size == 1) {
                "expected a recompute within the same manifest generation to stay quiet; got ${staleWarnings()}"
            }

            // A new sync arms the warning again, and the next computation of the resolution gives it. The sync does not
            // compute the resolution again, since a manifest set with the same bytes replaces no context.
            fx.coordinator.commitManifests("gradle", manifests())
            fx.awaitIdle()
            touchDescriptor()
            check(staleWarnings().size == 2) {
                "expected the staleness warning to re-arm after a fresh sync; got ${staleWarnings()}"
            }
        }

        test("staleness: live and wire agreeing (both declare nothing) never warns") {
            val ws = tempdir().realpathed()
            val fx = xdl.lsp.support.CoordinatorFixture()
            val schemaFile = writeSchemaFiles(ws, schema, bootstrap)

            val dirA = File(ws, "plugin-a/src/main/xdl").apply { mkdirs() }
            File(dirA, "com.example.a.xdl").writeText(
                "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"bar\"]] } }\n  ]\n}\n",
            )
            val dirB = File(ws, "plugin-b/src/main/xdl").apply { mkdirs() }
            File(dirB, "com.example.b.xdl").writeText(
                "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"bar\"]] } }\n  ]\n}\n",
            )

            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    buildManifest(ws, schemaFile, listOf(pluginPutting("com.example.a", "bar"), pluginPutting("com.example.b", "bar"))),
                    ContextManifest(
                        id = "schemas:plugin-a", displayName = "schemas:plugin-a", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(dirA.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                    ContextManifest(
                        id = "schemas:plugin-b", displayName = "schemas:plugin-b", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(dirB.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                ),
            )
            fx.awaitIdle()

            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "t {\n}\n")
            fx.awaitIdle()

            val staleWarnings = fx.client.warnings().filter { it.contains("roster and implication set may be stale") }
            check(staleWarnings.isEmpty()) { "expected NO staleness warning when live and wire agree; got $staleWarnings" }
        }
    }

    context("the conflict warning re-anchors on the settings host") {
        // The settings host shows the warnings located in the descriptors of plugins at its `plugins` property, or at
        // its head when it has none (see `pluginsBlockRange` in `Coordinator.kt`).

        test("HEADLINE: the conflict warning lands on the settings host, anchored at its own 'plugins [ … ]' block") {
            val (fx, ws) = fixtureWithSchema(schema, listOf(pluginPutting("com.example.a", "bar"), pluginPutting("com.example.b", "baz")), bootstrap = bootstrap)
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val settingsText = "settings {\n  plugins [\n    \"com.example.a\"\n    \"com.example.b\"\n  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.awaitIdle()

            val diags = latestDiags(fx, settingsUri)
            println("=== [HEADLINE host] settings diagnostics === " + diags.map { Diagnostics.messageText(it) })
            val warning = diags.firstOrNull {
                it.severity == DiagnosticSeverity.Warning && Diagnostics.messageText(it).contains("conflicting defaults for property 'map'")
            }
            check(warning != null) { "expected the conflict warning on the settings host; got $diags" }
            Diagnostics.codeOf(warning) shouldBe DiagnosticCodes.W_DEFAULT_CONFLICT
            warning.range shouldBe propertyRange(settingsText, "plugins")
        }

        test("a warning natively anchored in the host doc keeps its own range and is not duplicated at the plugins block") {
            val nativeConflictSchema = """
                trait Component { flag: Bool? }
                root Settings {
                  settings {
                    defaults: [default]?
                    plugins: [String]?
                  }
                }
                root JavaLibrary with Component {
                  javaLib {
                    name: String
                  }
                }
            """.trimIndent() + "\n"
            val (fx, ws) = fixtureWithSchema(nativeConflictSchema)
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val settingsText =
                "settings {\n" +
                    "  plugins [\n" +
                    "    \"com.example.a\"\n" +
                    "  ]\n" +
                    "  defaults [\n" +
                    "    Component { flag true }\n" +
                    "    Component { flag false }\n" +
                    "  ]\n" +
                    "}\n"
            fx.open(settingsUri, settingsText)
            fx.awaitIdle()

            val diags = latestDiags(fx, settingsUri)
            val warnings = diags.filter {
                it.severity == DiagnosticSeverity.Warning && Diagnostics.messageText(it).contains("conflicting defaults for property 'flag'")
            }
            check(warnings.size == 1) { "expected exactly one conflict warning (native, not duplicated at the plugins block); got $diags" }
            val pluginsRange = propertyRange(settingsText, "plugins")
            check(warnings.single().range != pluginsRange) {
                "expected the NATIVE warning to keep its own range (inside 'defaults [ … ]'), not the plugins-block anchor; got ${warnings.single().range}"
            }
        }

        test("live clear: fixing one plugin's live descriptor removes the conflict from the settings host") {
            val ws = tempdir().realpathed()
            val fx = xdl.lsp.support.CoordinatorFixture()
            val schemaFile = writeSchemaFiles(ws, schema, bootstrap)

            val schemasDir = File(ws, "build-logic/src/main/xdl").apply { mkdirs() }
            File(schemasDir, "com.example.a.xdl").writeText(
                "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"bar\"]] } }\n  ]\n}\n",
            )
            val pluginBFile = File(schemasDir, "com.example.b.xdl").apply {
                writeText("plugin {\n  defaults [\n    t { map { put [\"foo\": [\"baz\"]] } }\n  ]\n}\n")
            }

            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    buildManifest(
                        ws, schemaFile,
                        listOf(pluginPutting("com.example.a", "bar"), pluginPutting("com.example.b", "baz")),
                    ),
                    ContextManifest(
                        id = "schemas:build-logic", displayName = "schemas:build-logic", kind = "schemaSources",
                        selectors = listOf(FileSelector.SchemaSources(schemasDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    ),
                ),
            )
            fx.awaitIdle()

            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  plugins [\n    \"com.example.a\"\n    \"com.example.b\"\n  ]\n}\n")
            fx.awaitIdle()

            fun hasConflictWarning() = latestDiags(fx, settingsUri).any {
                it.severity == DiagnosticSeverity.Warning && Diagnostics.messageText(it).contains("conflicting defaults for property 'map'")
            }
            check(hasConflictWarning()) {
                "expected the conflict warning on the settings host before the fix; got ${latestDiags(fx, settingsUri)}"
            }

            // The plugin's author opens B's descriptor and fixes its value, with no edit of the settings host. The edit
            // of a descriptor reaches the open host (see `refreshPluginConsumers` in `Coordinator.kt`).
            fx.open(uriOf(pluginBFile), "plugin {\n  defaults [\n    t { map { put [\"foo\": [\"bar\"]] } }\n  ]\n}\n")
            fx.awaitIdle()

            check(!hasConflictWarning()) {
                "expected the conflict warning to clear on the settings host after the fix; got ${latestDiags(fx, settingsUri)}"
            }
        }

        test("no 'plugins' block in the host: the warning still lands, anchored at the fallback (settings body head), no crash") {
            val (fx, ws) = fixtureWithSchema(schema, listOf(pluginPutting("com.example.a", "bar"), pluginPutting("com.example.b", "baz")), bootstrap = bootstrap)
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val settingsText = "settings {\n}\n"
            fx.open(settingsUri, settingsText)
            fx.awaitIdle()

            val diags = latestDiags(fx, settingsUri)
            val warning = diags.firstOrNull {
                it.severity == DiagnosticSeverity.Warning && Diagnostics.messageText(it).contains("conflicting defaults for property 'map'")
            }
            check(warning != null) { "expected the fallback-anchored warning even with no 'plugins' block; got $diags" }
            warning.range shouldBe headRange(settingsText)
        }

        test("the §15.3 preset-interposition warning also lands on the host via the same re-anchor rule (class-generic)") {
            val presetSchema = """
                root Settings {
                  settings {
                    presets: [String: default]?
                    plugins: [String]?
                  }
                }
                record Dep {
                  tag: String = "none"
                }
                root DepHolder {
                  depHolder {
                    dep: Dep?
                  }
                }
            """.trimIndent() + "\n"
            val (fx, ws) = fixtureWithSchema(
                presetSchema,
                listOf(
                    PluginDefault(
                        "com.example.a",
                        "presets [\n  base: Dep { tag \"plugin-value\" }\n  bundle: DepHolder { dep base {} }\n]",
                        emptyList(),
                    ),
                ),
                bootstrap = "root PluginDescriptor {\n  plugin {\n    presets: [String: default]?\n  }\n}\n",
            )
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            fx.open(
                settingsUri,
                "settings {\n  plugins [\n    \"com.example.a\"\n  ]\n  presets [\n    base: Dep { tag \"settings-value\" }\n  ]\n}\n",
            )
            fx.awaitIdle()

            val diags = latestDiags(fx, settingsUri)
            println("=== [interposition host] settings diagnostics === " + diags.map { Diagnostics.messageText(it) })
            val warning = diags.firstOrNull {
                it.severity == DiagnosticSeverity.Warning && Diagnostics.messageText(it).contains("preset 'bundle' references 'base'")
            }
            check(warning != null) { "expected the interposition warning on the settings host; got $diags" }
            Diagnostics.codeOf(warning) shouldBe DiagnosticCodes.W_PRESET_INTERPOSITION
        }
    }
})
