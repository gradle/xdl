package xdl.lsp.manifest

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.of
import io.kotest.property.arbitrary.orNull
import io.kotest.property.checkAll
import java.io.File

/**
 * The round trip of the format and its layout, in which [MultiverseRead] reads back unchanged a universe that
 * [UniverseFiles] writes.
 */
class UniverseRoundTripSpec : FunSpec({

    test("read-back == canonicalized(written), through real manifest + universe files") {
        val roots = tempdir()
        var generation = 0
        checkAll(120, Arb.list(arbUniverse, 1..3)) { raw ->
            val buildDir = File(roots, "b${generation++}").apply { mkdirs() }
            val universes = raw.map { rebase(it, buildDir) }
            val addresses = UniverseFiles(buildDir).write(universes)
            ManifestWriter(buildDir).write(addresses)

            val warnings = mutableListOf<String>()
            val loaded = MultiverseRead.load(buildDir) { warnings += it }!!

            warnings shouldBe emptyList()
            loaded.universes shouldBe writeOrder(universes).map(::canonicalize)
            loaded.entries.map { it.address } shouldBe addresses
        }
    }
})

/**
 * [u] with each of its paths under [buildDir]. The reader then drops no path as an escape, and the property checks
 * the format only.
 */
private fun rebase(u: Universe, buildDir: File): Universe {
    fun under(p: File) = File(buildDir, p.path.trimStart('/'))
    return u.copy(
        buildRootDir = under(u.buildRootDir),
        selectors = u.selectors.map { s -> s.copy(root = under(s.root), paths = s.paths.map(::under)) },
        members = u.members.map { m -> m.copy(path = under(m.path)) },
    )
}

// region Writer normalizations

/** [universes] in the order of [UniverseFiles.write], which is the order of the manifest and of the read-back. */
private fun writeOrder(universes: List<Universe>): List<Universe> =
    universes.sortedWith(compareBy({ it.kind }, { it.buildPath }, { it.projectPath ?: "" }))

/**
 * [u] with its lists sorted as [UniverseFiles] sorts them (`docs/specs/multiverse-manifest.md` §5). A member's `kind`
 * needs no change, since [UniverseFiles] leaves out only the default (§4.3).
 */
private fun canonicalize(u: Universe): Universe = u.copy(
    selectors = u.selectors
        .sortedWith(
            compareBy({ it.kind }, { it.root.invariantSeparatorsPath }, { it.glob.joinToString(",") }, { it.role }),
        )
        .map { s -> s.copy(paths = s.paths.sortedBy { it.invariantSeparatorsPath }) },
    members = u.members.sortedBy { it.documentName },
    pluginDefaults = u.pluginDefaults.sortedBy { it.pluginId }.map { it.copy(dependsOn = it.dependsOn.sorted()) },
)

// endregion

// region Generators

/**
 * Free text with quotes, backslashes, control and non-ASCII characters, so that the property checks the escaping both
 * ways.
 */
private val arbText = Arb.of(
    "plain",
    "",
    "with \"quotes\"",
    "back\\slash",
    "line\nbreak",
    "tab\there",
    "ctrl\u0001char",
    "unicode ✓ Ω",
    "vendor.jar!META-INF/xdl/vendor.xdl",
)

/**
 * Absolute paths for which `File(p).path == p`. `File` removes a doubled or a trailing separator. That is a property
 * of `File` and not of the format, so no generated path has one.
 */
private val arbPath: Arb<File> =
    Arb.list(Arb.of("root", "lib", "src", "main", "xdl", "build-logic", "sub dir", "a.b"), 1..3)
        .map { File("/" + it.joinToString("/")) }

private val arbGradlePath = Arb.of(":", ":build-logic", ":lib", ":a:b")

private val arbSelector: Arb<Selector> = arbitrary {
    Selector(
        kind = Arb.of(SELECTOR_CONFIG_SCRIPTS, SELECTOR_PLUGIN_SOURCES).bind(),
        root = arbPath.bind(),
        glob = Arb.list(Arb.of("*.xdls", "*.xdl", "**/*.gradle.xdl", SETTINGS_FILE, BUILD_FILE), 0..2).bind(),
        role = Arb.of(ROLE_CONFIG, ROLE_SOURCE, ROLE_LIBRARY, ROLE_DEFAULTS, ROLE_GENERATED).bind(),
        owningBuildPath = arbGradlePath.orNull(0.5).bind(),
        owningProjectPath = arbGradlePath.orNull(0.5).bind(),
        layer = Arb.of(LAYER_SETTINGS, LAYER_PROJECT).orNull(0.5).bind(),
        paths = Arb.list(arbPath, 0..3).bind(),
    )
}

private val arbMember: Arb<Member> = arbitrary {
    val kind = Arb.of(MEMBER_KIND_SCHEMA, MEMBER_KIND_DESCRIPTOR).bind()
    Member(
        documentName = arbText.bind(),
        path = arbPath.bind(),
        role = Arb.of(ROLE_SOURCE, ROLE_LIBRARY).bind(),
        readOnly = Arb.boolean().bind(),
        owner = arbText.orNull(0.4).bind(),
        owningBuildPath = arbGradlePath.orNull(0.5).bind(),
        owningProjectPath = arbGradlePath.orNull(0.5).bind(),
        kind = kind,
        // `Member` refuses a descriptor member without a plugin id.
        pluginId = if (kind == MEMBER_KIND_DESCRIPTOR) arbText.bind() else arbText.orNull(0.5).bind(),
    )
}

private val arbPluginDefault: Arb<PluginDefault> = arbitrary {
    PluginDefault(
        pluginId = Arb.of("com.example.base", "com.example.conv", "org.acme").bind(),
        defaults = arbText.bind(),
        dependsOn = Arb.list(Arb.of("com.example.base", "com.example.core", "org.acme"), 0..3).bind(),
    )
}

private val arbUniverse: Arb<Universe> = arbitrary {
    Universe(
        kind = Arb.of(KIND_BUILD_SCRIPTS, KIND_PLUGIN_SOURCES).bind(),
        buildPath = arbGradlePath.bind(),
        buildRootDir = arbPath.bind(),
        projectPath = arbGradlePath.orNull(0.4).bind(),
        selectors = Arb.list(arbSelector, 0..3).bind(),
        members = Arb.list(arbMember, 0..3).bind(),
        pluginDefaults = Arb.list(arbPluginDefault, 0..2).bind(),
    )
}

// endregion
