package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import xdl.lsp.internal.Uris
import xdl.lsp.manifest.KIND_BUILD_SCRIPTS
import xdl.lsp.manifest.KIND_PLUGIN_SOURCES
import xdl.lsp.manifest.MEMBER_KIND_DESCRIPTOR
import xdl.lsp.manifest.ManifestLayout
import xdl.lsp.manifest.ManifestWriter
import xdl.lsp.manifest.Member
import xdl.lsp.manifest.ROLE_CONFIG
import xdl.lsp.manifest.ROLE_DEFAULTS
import xdl.lsp.manifest.ROLE_GENERATED
import xdl.lsp.manifest.ROLE_LIBRARY
import xdl.lsp.manifest.ROLE_SOURCE
import xdl.lsp.manifest.SELECTOR_CONFIG_SCRIPTS
import xdl.lsp.manifest.SELECTOR_PLUGIN_SOURCES
import xdl.lsp.manifest.LAYER_PROJECT
import xdl.lsp.manifest.LAYER_SETTINGS
import xdl.lsp.manifest.Selector
import xdl.lsp.manifest.Universe
import xdl.lsp.manifest.UniverseFiles
import java.io.File

/**
 * The mapping by [MultiverseLoader] of a [Universe] of `:xdl-lsp-manifest` onto the [ContextManifest] that
 * [ContextSet] routes by: the selectors of each role, the `library` directories read from disk, the order of the
 * members and the `displayName`. The tests build the values of the format directly, since the disk format is the
 * concern of its reader in `:xdl-lsp-manifest`, `MultiverseRead`.
 */
class MultiverseLoaderSpec : FunSpec({

    fun file(root: File, rel: String, text: String = ""): File =
        File(root, rel).apply { parentFile.mkdirs(); writeText(text) }

    fun universe(
        kind: String,
        rootDir: File,
        buildPath: String = ":",
        projectPath: String? = null,
        selectors: List<Selector> = emptyList(),
        members: List<Member> = emptyList(),
        pluginDefaults: List<PluginDefault> = emptyList(),
    ) = Universe(kind, buildPath, rootDir, projectPath, selectors, members, pluginDefaults)

    fun bootstrapMember(path: File) = Member(
        documentName = "settings-bootstrap.xdls", path = path, role = ROLE_LIBRARY, readOnly = true,
        owner = "gradle-bootstrap", owningBuildPath = null, owningProjectPath = null,
    )

    test("maps a two-universe build: build-scripts (config + folded library) and plugin-sources (source)") {
        val ws = tempdir().realpathed()
        val bootstrap = file(ws, ".gradle/xdl/bootstrap/settings-bootstrap.xdls", "package xdl.gradle.bootstrap\n")
        val libSchemas = File(ws, "build-logic/src/main/xdl").apply { mkdirs() }
        val widget = file(ws, "build-logic/src/main/xdl/widget.xdls", "package my.lib\nrecord Widget { name: String }\n")

        val buildScripts = MultiverseLoader.toContextManifest(
            "aaa",
            universe(
                KIND_BUILD_SCRIPTS, ws,
                selectors = listOf(
                    Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf("**/*.gradle.xdl"), ROLE_CONFIG),
                    // The source directory of the producing project, folded in as a `library` selector.
                    Selector(SELECTOR_PLUGIN_SOURCES, libSchemas, listOf("*.xdls", "*.xdl"), ROLE_LIBRARY),
                ),
                members = listOf(bootstrapMember(bootstrap)),
            ),
        )
        val schemaSources = MultiverseLoader.toContextManifest(
            "bbb",
            universe(
                KIND_PLUGIN_SOURCES, File(ws, "build-logic"), buildPath = ":build-logic", projectPath = ":",
                selectors = listOf(Selector(SELECTOR_PLUGIN_SOURCES, libSchemas, listOf("*.xdls", "*.xdl"), ROLE_SOURCE)),
                members = listOf(bootstrapMember(bootstrap)),
            ),
        )

        buildScripts.id shouldBe "aaa"
        buildScripts.kind shouldBe KIND_BUILD_SCRIPTS
        buildScripts.displayName shouldBe "root build scripts"
        buildScripts.selectors shouldBe listOf(FileSelector.ConfigScripts(ws.toPath()))
        // The bootstrap schema, declared and read-only, and the schema of the library's directory, read from disk and
        // writable.
        buildScripts.members.map { it.uri } shouldContainExactlyInAnyOrder
            listOf(Uris.toUri(bootstrap.toPath()), Uris.toUri(widget.toPath()))
        buildScripts.members.single { it.uri == Uris.toUri(bootstrap.toPath()) }.readOnly shouldBe true
        buildScripts.members.single { it.uri == Uris.toUri(widget.toPath()) }.readOnly shouldBe false

        schemaSources.kind shouldBe KIND_PLUGIN_SOURCES
        schemaSources.displayName shouldBe ":build-logic schemas"
        schemaSources.selectors shouldBe
            listOf(FileSelector.SchemaSources(libSchemas.toPath(), listOf("*.xdls", "*.xdl")))

        // A build script routes to the universe of build scripts, and the producing project's schema to its source
        // context, which the `library` selector does not claim.
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        contexts.commit("multiverse:${ws.toPath()}", listOf(buildScripts, schemaSources))
        contexts.home(Uris.toUri(file(ws, "settings.gradle.xdl").toPath())).id shouldBe "aaa"
        contexts.home(Uris.toUri(widget.toPath())).id shouldBe "bbb"
    }

    test("no manifest yields no universes (LSP falls back to its native scan)") {
        val ws = tempdir().realpathed()
        MultiverseLoader.loadUniverses(ws.toPath()) shouldBe MultiverseLoader.Loaded(null, emptyList())
    }

    test("loadUniverses carries each universe's CONTENT ADDRESS through as the context id") {
        val ws = tempdir().realpathed()
        // The id of a context is the address that names the universe's file, so it stays the same across a sync that
        // writes the same content.
        val addresses = UniverseFiles(ws).write(
            listOf(
                universe(KIND_BUILD_SCRIPTS, ws),
                universe(KIND_PLUGIN_SOURCES, File(ws, "lib"), buildPath = ":lib", projectPath = ":"),
            ),
        )
        ManifestWriter(ws).write(addresses)

        val loaded = MultiverseLoader.loadUniverses(ws.toPath())
        loaded.manifest?.fileName?.toString() shouldBe ManifestLayout.fileNameFor(1)
        loaded.universes.map { it.id } shouldBe addresses
        loaded.universes.map { it.kind } shouldBe listOf(KIND_BUILD_SCRIPTS, KIND_PLUGIN_SOURCES)
    }

    test("a transport warning reaches the LSP under the 'multiverse: ' prefix") {
        val ws = tempdir().realpathed()
        // The messages of the format have no prefix, and the mapping adds the prefix of the server's log lines.
        ManifestWriter(ws).write(listOf("absent"))

        val warnings = mutableListOf<String>()
        MultiverseLoader.loadUniverses(ws.toPath()) { warnings += it }.universes shouldBe emptyList()
        warnings.single().let {
            it shouldStartWith "multiverse: "
            it shouldContain "absent"
        }
    }

    test("a config-scripts/defaults selector becomes a declared defaults host, not a routing claim (D2)") {
        val ws = tempdir().realpathed()
        // The settings file as a defaults host, a selector of build scripts with the role `defaults`. It adds to
        // `ContextManifest.defaultsHosts`, and no second `ConfigScripts` selector, since the config selector claims
        // the file already.
        val bs = MultiverseLoader.toContextManifest(
            "bs",
            universe(
                KIND_BUILD_SCRIPTS, ws,
                selectors = listOf(
                    Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf("**/*.gradle.xdl"), ROLE_CONFIG),
                    Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf("settings.gradle.xdl"), ROLE_DEFAULTS, layer = LAYER_SETTINGS),
                    Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf("build.gradle.xdl"), ROLE_DEFAULTS, layer = LAYER_PROJECT),
                ),
                pluginDefaults = listOf(
                    PluginDefault("com.example.conv", "defaults {\n  app { name \"x\" }\n}", listOf("com.example.base")),
                ),
            ),
        )

        bs.selectors shouldBe listOf(FileSelector.ConfigScripts(ws.toPath()))
        // The settings and project hosts carry their layer, and the contributions of plugins are an array of the
        // universe.
        bs.defaultsHosts shouldBe listOf(
            DefaultsHost(ws.toPath(), "settings.gradle.xdl", LAYER_SETTINGS),
            DefaultsHost(ws.toPath(), "build.gradle.xdl", LAYER_PROJECT),
        )
        bs.pluginDefaults shouldBe listOf(
            PluginDefault("com.example.conv", "defaults {\n  app { name \"x\" }\n}", listOf("com.example.base")),
        )
    }

    test("a config selector's precise paths populate configScriptPaths (v7)") {
        val ws = tempdir().realpathed()
        val bs = MultiverseLoader.toContextManifest(
            "bs",
            universe(
                KIND_BUILD_SCRIPTS, ws,
                selectors = listOf(
                    Selector(
                        SELECTOR_CONFIG_SCRIPTS, ws, listOf("**/*.gradle.xdl"), ROLE_CONFIG,
                        paths = listOf(File(ws, "settings.gradle.xdl"), File(ws, "sub/build.gradle.xdl")),
                    ),
                ),
            ),
        )

        // The selector routes by its directory, and its list of files serves the eager pass.
        bs.selectors shouldBe listOf(FileSelector.ConfigScripts(ws.toPath()))
        bs.configScriptPaths shouldBe listOf(
            File(ws, "settings.gradle.xdl").toPath(),
            File(ws, "sub/build.gradle.xdl").toPath(),
        )
    }

    test("a plugin-sources/generated selector becomes a declared generated root, not a source routing claim (v4)") {
        val ws = tempdir().realpathed()
        // The copies that codegen writes, a plugin-sources selector with the role `generated` over `META-INF/xdl`. It
        // adds to `ContextManifest.generatedRoots`, and no `SchemaSources` selector, which would read the copies as
        // sources.
        val genDir = File(ws, "lib/build/generated/xdl/resources/META-INF/xdl")
        val srcDir = File(ws, "lib/src/main/xdl")
        val ss = MultiverseLoader.toContextManifest(
            "ss",
            universe(
                KIND_PLUGIN_SOURCES, File(ws, "lib"), projectPath = ":lib",
                selectors = listOf(
                    Selector(SELECTOR_PLUGIN_SOURCES, srcDir, listOf("*.xdls", "*.xdl"), ROLE_SOURCE),
                    Selector(SELECTOR_PLUGIN_SOURCES, genDir, listOf("**/*.xdls", "**/*.xdl"), ROLE_GENERATED),
                ),
            ),
        )

        // The source selector routes, and the generated selector does not.
        ss.selectors shouldBe listOf(FileSelector.SchemaSources(srcDir.toPath(), listOf("*.xdls", "*.xdl")))
        ss.generatedRoots shouldBe listOf(GeneratedRoot(genDir.toPath()))
    }

    test("a selector kind this LSP does not know is skipped; the universe's known selectors still map") {
        val ws = tempdir().realpathed()
        // Within a format version, an unrecognized kind of selector costs that selector, and not the universe.
        val bs = MultiverseLoader.toContextManifest(
            "bs",
            universe(
                KIND_BUILD_SCRIPTS, ws,
                selectors = listOf(
                    Selector("something-newer", ws, listOf("*.xdls"), ROLE_SOURCE),
                    Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf("**/*.gradle.xdl"), ROLE_CONFIG),
                ),
            ),
        )

        bs.selectors shouldBe listOf(FileSelector.ConfigScripts(ws.toPath()))
    }

    test("displayName names the build and, for plugin-sources, the project") {
        val ws = tempdir().realpathed()
        fun name(kind: String, buildPath: String, projectPath: String?) = MultiverseLoader
            .toContextManifest("x", universe(kind, ws, buildPath = buildPath, projectPath = projectPath))
            .displayName

        name(KIND_BUILD_SCRIPTS, ":", null) shouldBe "root build scripts"
        name(KIND_BUILD_SCRIPTS, ":build-logic", null) shouldBe ":build-logic build scripts"
        name(KIND_PLUGIN_SOURCES, ":build-logic", ":") shouldBe ":build-logic schemas"
        name(KIND_PLUGIN_SOURCES, ":build-logic", ":lib") shouldBe ":build-logic:lib schemas"
    }

    context("descriptor members") {
        // A `kind: "descriptor"` member is the `.xdl` defaults document of a binary plugin
        // (`docs/specs/multiverse-manifest.md` §4.3). It joins `descriptorMembers`, and not `members`, which feed the
        // registry.

        test("a universe mixing a schema and a descriptor member sorts each into its own list (R1)") {
            val ws = tempdir().realpathed()
            val bootstrap = file(ws, ".gradle/xdl/bootstrap/settings-bootstrap.xdls", "package xdl.gradle.bootstrap\n")
            val descriptorFile = file(ws, ".gradle/xdl/derived/vendor.jar_META-INF_xdl_vendor.xdl", "plugin {\n}\n")

            val ss = MultiverseLoader.toContextManifest(
                "ss",
                universe(
                    KIND_PLUGIN_SOURCES, File(ws, "lib"), projectPath = ":lib",
                    members = listOf(
                        bootstrapMember(bootstrap),
                        Member(
                            documentName = "vendor.jar!META-INF/xdl/vendor.xdl", path = descriptorFile,
                            role = ROLE_LIBRARY, readOnly = true, owner = null,
                            owningBuildPath = null, owningProjectPath = null,
                            kind = MEMBER_KIND_DESCRIPTOR, pluginId = "vendor",
                        ),
                    ),
                ),
            )

            ss.members.map { it.uri } shouldBe listOf(Uris.toUri(bootstrap.toPath()))
            ss.descriptorMembers shouldBe listOf(DescriptorRef(pluginId = "vendor", uri = Uris.toUri(descriptorFile.toPath())))
        }

        test("a library selector's live '.xdl' rides as a DescriptorRef, its '.xdls' siblings as members") {
            val ws = tempdir().realpathed()
            // The descriptor of a project dependency, which would otherwise give no member, and stay out of the scan of
            // siblings.
            val libDir = File(ws, "build-logic/src/main/xdl").apply { mkdirs() }
            val schema = file(ws, "build-logic/src/main/xdl/widget.xdls", "package my.lib\n")
            val descriptor = file(ws, "build-logic/src/main/xdl/plugin-b.xdl", "plugin {\n}\n")

            val bs = MultiverseLoader.toContextManifest(
                "bs",
                universe(
                    KIND_BUILD_SCRIPTS, ws,
                    selectors = listOf(Selector(SELECTOR_PLUGIN_SOURCES, libDir, listOf("*.xdls", "*.xdl"), ROLE_LIBRARY)),
                ),
            )

            bs.selectors shouldBe emptyList()
            bs.members shouldBe listOf(MemberRef(uri = Uris.toUri(schema.toPath()), readOnly = false))
            bs.descriptorMembers shouldBe listOf(DescriptorRef(pluginId = "plugin-b", uri = Uris.toUri(descriptor.toPath())))
        }
    }

    test("E8: a defaults selector missing 'layer' or 'glob' is dropped with a warning; other hosts still load") {
        // The format reads the `layer` of a `defaults` selector as optional, since the rule of the role is this
        // mapping's. The mapping warns and drops only that host.
        val ws = tempdir().realpathed()
        val warnings = mutableListOf<String>()
        val bs = MultiverseLoader.toContextManifest(
            "bs",
            universe(
                KIND_BUILD_SCRIPTS, ws,
                selectors = listOf(
                    Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf("**/*.gradle.xdl"), ROLE_CONFIG),
                    Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf("settings.gradle.xdl"), ROLE_DEFAULTS),
                    Selector(SELECTOR_CONFIG_SCRIPTS, ws, emptyList(), ROLE_DEFAULTS, layer = LAYER_SETTINGS),
                    Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf("build.gradle.xdl"), ROLE_DEFAULTS, layer = LAYER_PROJECT),
                ),
            ),
        ) { warnings += it }

        // Only the well-formed host, `project`, stays.
        bs.defaultsHosts shouldBe listOf(DefaultsHost(ws.toPath(), "build.gradle.xdl", LAYER_PROJECT))
        warnings.joinToString("\n").let {
            it shouldContain "bs"
            it shouldContain "layer"
            it shouldContain "glob"
        }
    }

    test("F-READ: a defaults host whose glob escapes its selector root is dropped; well-formed hosts load") {
        // A defaults host's `root.resolve(glob)` is a path read from the universe file. The reader of the format
        // confines the selector's root, and a glob with `..` could lead out of it.
        val ws = tempdir().realpathed()
        val warnings = mutableListOf<String>()
        val bs = MultiverseLoader.toContextManifest(
            "bs",
            universe(
                KIND_BUILD_SCRIPTS, ws,
                selectors = listOf(
                    Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf("**/*.gradle.xdl"), ROLE_CONFIG),
                    Selector(
                        SELECTOR_CONFIG_SCRIPTS, ws, listOf("../../../../etc/evil.gradle.xdl"),
                        ROLE_DEFAULTS, layer = LAYER_SETTINGS,
                    ),
                    Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf("build.gradle.xdl"), ROLE_DEFAULTS, layer = LAYER_PROJECT),
                ),
            ),
        ) { warnings += it }

        bs.defaultsHosts shouldBe listOf(DefaultsHost(ws.toPath(), "build.gradle.xdl", LAYER_PROJECT))
        warnings.joinToString("\n").let {
            it shouldContain "bs"
            it.lowercase() shouldContain "build tree"
        }
    }
})
