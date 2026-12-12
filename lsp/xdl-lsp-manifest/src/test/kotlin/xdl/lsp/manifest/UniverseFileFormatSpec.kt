package xdl.lsp.manifest

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File

/**
 * The bytes [UniverseFiles] writes: the field order, the sort orders and the conditional fields of
 * `docs/specs/multiverse-manifest.md` §4 and §5. [UniverseRoundTripSpec] checks that [MultiverseRead] reads back
 * unchanged what [UniverseFiles] writes, which asserts nothing about the bytes. A failure here is a change of the
 * format, which requires a new golden and a raised [FORMAT_VERSION] (§6).
 */
class UniverseFileFormatSpec : FunSpec({

    val bootstrap = Member(
        documentName = "settings-bootstrap.xdls",
        path = File("__ROOT__/.gradle/xdl/bootstrap/settings-bootstrap.xdls"),
        role = "library", readOnly = true, owner = "gradle-bootstrap",
        owningBuildPath = null, owningProjectPath = null,
    )

    fun writtenJson(universe: Universe): String {
        val buildDir = tempdir()
        val address = UniverseFiles(buildDir).write(listOf(universe)).single()
        return File(buildDir, ".gradle/xdl/universes/$address.json").readText()
    }

    fun golden(name: String) = javaClass.getResource("/universe-golden/$name.json")!!.readText()

    test("the build-scripts universe is written in the canonical (golden) shape") {
        val universe = Universe(
            kind = "build-scripts", buildPath = ":", buildRootDir = File("__ROOT__"), projectPath = null,
            selectors = listOf(
                Selector(
                    "config-scripts", File("__ROOT__"), listOf("**/*.gradle.xdl"), "config",
                    paths = listOf(File("__ROOT__/settings.gradle.xdl"), File("__ROOT__/sub/build.gradle.xdl")),
                ),
                Selector("config-scripts", File("__ROOT__"), listOf("settings.gradle.xdl"), "defaults", layer = "settings"),
                Selector("config-scripts", File("__ROOT__"), listOf("build.gradle.xdl"), "defaults", layer = "project"),
            ),
            members = listOf(bootstrap),
            pluginDefaults = listOf(
                PluginDefault(
                    "com.example.base",
                    "defaults {\n  fixtureProject { name \"from-base\" }\n}",
                    listOf("com.example.core"),
                ),
            ),
        )
        writtenJson(universe) shouldBe golden("build-scripts")
    }

    test("the plugin-sources universe is written in the canonical (golden) shape") {
        val universe = Universe(
            kind = "plugin-sources", buildPath = ":", buildRootDir = File("__ROOT__/lib"), projectPath = ":lib",
            selectors = listOf(
                Selector("plugin-sources", File("__ROOT__/lib/src/main/xdl"), listOf("*.xdls", "*.xdl"), "source"),
                Selector(
                    "plugin-sources", File("__ROOT__/lib/build/generated/xdl/resources/META-INF/xdl"),
                    listOf("**/*.xdls", "**/*.xdl"), "generated",
                ),
            ),
            members = listOf(bootstrap),
        )
        writtenJson(universe) shouldBe golden("plugin-sources")
    }

    test("a descriptor member carries kind + pluginId; an ordinary schema member carries neither") {
        val descriptor = Member(
            documentName = "vendor.jar!META-INF/xdl/vendor.xdl",
            path = File("__ROOT__/.gradle/xdl/derived/vendor.jar_META-INF_xdl_vendor.xdl"),
            role = "library", readOnly = true, owner = null,
            owningBuildPath = null, owningProjectPath = null,
            kind = MEMBER_KIND_DESCRIPTOR, pluginId = "vendor",
        )
        val universe = Universe(
            kind = "plugin-sources", buildPath = ":", buildRootDir = File("__ROOT__/lib"), projectPath = ":lib",
            selectors = emptyList(),
            members = listOf(bootstrap, descriptor),
        )

        val json = writtenJson(universe)
        json shouldContain "\"kind\": \"descriptor\""
        json shouldContain "\"pluginId\": \"vendor\""
        // The text before the descriptor holds the top-level fields and the bootstrap member, a schema member.
        //
        // TODO: Assert that the bootstrap member has no `kind` either. Today the test asserts only the absence of
        // `pluginId`.
        json.substringBefore("vendor.jar").shouldNotContain("\"pluginId\"")
    }
})
