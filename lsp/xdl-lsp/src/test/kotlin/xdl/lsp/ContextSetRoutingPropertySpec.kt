package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import xdl.lsp.internal.Uris
import java.io.File
import java.nio.file.Path
import kotlin.random.Random

/**
 * The routing of [ContextSet.home], checked against `naiveHome`, a reference that this spec writes apart from the
 * code of [ContextSet]. A difference then shows a defect of the routing, not a copy of the code under test.
 *
 * The spec creates the directories `dirs` and each file of [fileNamePool] in each of them once, with a foreign
 * `settings.gradle.kts` in `A/A2`. A sample writes nothing to the file system.
 */
class ContextSetRoutingPropertySpec : FunSpec({

    val ws = tempdir().realpathed()
    fun mkdir(rel: String): File = File(ws, rel).apply { mkdirs() }

    /**
     * The directories, by index 0 for the root, 1 for `A`, 2 for `A/A1`, 3 for `A/A2` and 4 for `B`. Their depths
     * differ, so that a longest claim has several to choose from.
     */
    val dirs = listOf(ws, mkdir("A"), mkdir("A/A1"), mkdir("A/A2"), mkdir("B"))
    val normDirs: List<Path> = dirs.map { Uris.normalize(it.toPath()) }
    for (d in normDirs) for (f in fileNamePool) File(d.toFile(), f).writeText("")
    // A nested build that no manifest models, below a selector rooted at the root or at `A` (see
    // `crossesForeignSettingsBoundary` in `ContextSet.kt`).
    File(normDirs[3].toFile(), "settings.gradle.kts").writeText("")

    fun uriOf(dirIndex: Int, name: String): String = normDirs[dirIndex].resolve(name).toUri().toString()

    fun name(scenario: List<GenPartition>): List<NamedPartition> = scenario.mapIndexed { pi, partition ->
        NamedPartition("p$pi", partition.contexts.mapIndexed { ci, ctx -> NamedContext("p${pi}_c$ci", ctx) })
    }

    fun toFileSelector(gen: GenSelector): FileSelector =
        if (gen.isConfigScripts) FileSelector.ConfigScripts(normDirs[gen.dirIndex])
        else FileSelector.SchemaSources(normDirs[gen.dirIndex], gen.globs)

    fun commitAll(contexts: ContextSet, named: List<NamedPartition>) {
        for (partition in named) {
            val manifests = partition.contexts.map { nc ->
                ContextManifest(
                    id = nc.id,
                    displayName = nc.id,
                    kind = "test",
                    selectors = nc.spec.selectors.map(::toFileSelector),
                    members = nc.spec.memberFile?.let { (d, f) -> listOf(MemberRef(uriOf(d, f), readOnly = false)) } ?: emptyList(),
                )
            }
            contexts.commit(partition.partitionId, manifests)
        }
    }

    fun naiveCrossesForeignBoundary(root: Path, file: Path): Boolean {
        var dir = file.parent
        while (dir != null && dir != root && dir.startsWith(root)) {
            val hasMarker = dir.toFile().listFiles()?.any { it.name.startsWith("settings.gradle") } == true
            if (hasMarker) return true
            dir = dir.parent
        }
        return false
    }

    fun naiveClaimStrength(selector: FileSelector, path: Path): Int? = when (selector) {
        is FileSelector.ConfigScripts -> {
            val fname = path.fileName?.toString()
            if (fname != null && fname.endsWith(".gradle.xdl") && path.startsWith(selector.rootDir) &&
                !naiveCrossesForeignBoundary(selector.rootDir, path)
            ) {
                selector.rootDir.nameCount
            } else {
                null
            }
        }
        is FileSelector.SchemaSources -> {
            val fname = path.fileName?.toString()
            val isSchema = fname != null && fname.endsWith(".xdls") && selector.claims(".xdls") && path.parent == selector.dir
            val isSourceConfig = fname != null && fname.endsWith(".xdl") && !fname.endsWith(".gradle.xdl") &&
                selector.claims(".xdl") && path.parent == selector.dir
            if (isSchema || isSourceConfig) selector.dir.nameCount else null
        }
    }

    /** The winning context id for [uri] under [named]'s commit order, or [ContextSet.FALLBACK_ID]. */
    fun naiveHome(named: List<NamedPartition>, uri: String): String {
        val path = Uris.normalizedPath(uri) ?: return ContextSet.FALLBACK_ID
        var bestId: String? = null
        var bestStrength = -1
        var bestPriority = Int.MAX_VALUE
        for ((priority, partition) in named.withIndex()) {
            for (nc in partition.contexts) {
                val strength = nc.spec.selectors.mapNotNull { naiveClaimStrength(toFileSelector(it), path) }.maxOrNull() ?: continue
                val better = strength > bestStrength ||
                    (strength == bestStrength && priority < bestPriority) ||
                    (strength == bestStrength && priority == bestPriority && nc.id < (bestId ?: ""))
                if (better) {
                    bestId = nc.id
                    bestStrength = strength
                    bestPriority = priority
                }
            }
        }
        bestId?.let { return it }

        val canonical = Uris.canonicalUri(uri)
        var memberBestId: String? = null
        var memberBestPriority = Int.MAX_VALUE
        for ((priority, partition) in named.withIndex()) {
            for (nc in partition.contexts) {
                val declares = nc.spec.memberFile?.let { (d, f) -> Uris.canonicalUri(uriOf(d, f)) == canonical } == true
                val better = declares &&
                    (priority < memberBestPriority || (priority == memberBestPriority && nc.id < (memberBestId ?: "")))
                if (better) {
                    memberBestId = nc.id
                    memberBestPriority = priority
                }
            }
        }
        return memberBestId ?: ContextSet.FALLBACK_ID
    }

    test("home() matches an independent longest-path/tie-break reference over random selector trees") {
        checkAll(150, arbScenario, arbQueries) { scenario, queries ->
            val named = name(scenario)
            val contexts = ContextSet(DocumentPool())
            commitAll(contexts, named)
            for ((d, f) in queries) {
                val uri = uriOf(d, f)
                withClue("uri=$uri\nscenario=$scenario") {
                    contexts.home(uri).id shouldBe naiveHome(named, uri)
                }
            }
        }
    }

    test("permuting partition commit order changes home() results only per the documented priority tie-break") {
        checkAll(80, arbScenario, arbQueries, Arb.long()) { scenario, queries, seed ->
            val named = name(scenario)
            if (named.size < 2) return@checkAll
            val shuffled = named.shuffled(Random(seed))

            val originalContexts = ContextSet(DocumentPool()).also { commitAll(it, named) }
            val shuffledContexts = ContextSet(DocumentPool()).also { commitAll(it, shuffled) }

            for ((d, f) in queries) {
                val uri = uriOf(d, f)
                withClue("uri=$uri\noriginal=$named\nshuffled=$shuffled") {
                    originalContexts.home(uri).id shouldBe naiveHome(named, uri)
                    shuffledContexts.home(uri).id shouldBe naiveHome(shuffled, uri)
                }
            }
        }
    }

    test("the pool partitions exactly into fallback members and provider-claimed/declared members") {
        checkAll(150, arbScenario, arbQueries) { scenario, queries ->
            val named = name(scenario)
            val pool = DocumentPool()
            val contexts = ContextSet(pool)
            commitAll(contexts, named)

            // The pool holds only `.xdls` documents (see `DocumentPool`), so the test pools only the `.xdls` files.
            val declaredMemberUris = named.flatMap { it.contexts }.mapNotNull { it.spec.memberFile?.let { (d, f) -> uriOf(d, f) } }
            val allUris = (queries.map { (d, f) -> uriOf(d, f) } + declaredMemberUris).distinct().filter { it.endsWith(".xdls") }
            for (uri in allUris) pool.upsert(uri, "")

            val fallbackMembers = contexts.fallback.members().toSet()
            // The members of a context include declared members that are not in the pool (see `membersOf` in
            // `ContextSet.kt`). Only the `.xdls` files are kept, all of them pooled, so that the comparison is a
            // partition and not a containment.
            val providerMembers = contexts.all().filter { !it.isFallback }
                .flatMapTo(HashSet()) { it.members() }
                .filterTo(HashSet()) { it.endsWith(".xdls") }

            withClue("scenario=$scenario") {
                (fallbackMembers intersect providerMembers) shouldBe emptySet<String>()
                (fallbackMembers union providerMembers) shouldBe pool.knownCanonicalUris().toSet()
            }
        }
    }
})

// region Generators
// A generated directory is an index into the spec's `dirs`.

private val fileNamePool = listOf("s1.gradle.xdl", "s2.gradle.xdl", "lib.xdls", "other.xdls", "plugin.xdl", "readme.txt")
private val globsPool = listOf(listOf("*.xdls"), listOf("*.xdls", "*.xdl"))

private data class GenSelector(val isConfigScripts: Boolean, val dirIndex: Int, val globs: List<String>)
private data class GenContext(val selectors: List<GenSelector>, val memberFile: Pair<Int, String>?)
private data class GenPartition(val contexts: List<GenContext>)

private data class NamedContext(val id: String, val spec: GenContext)
private data class NamedPartition(val partitionId: String, val contexts: List<NamedContext>)

private val arbDirIndex: Arb<Int> = Arb.int(0..4)
private val arbSelector: Arb<GenSelector> = Arb.bind(
    Arb.boolean(), arbDirIndex, Arb.element(globsPool),
) { isConfig, dirIdx, globs -> GenSelector(isConfig, dirIdx, globs) }

private val arbMemberFile: Arb<Pair<Int, String>?> = Arb.choice(
    Arb.constant(null),
    Arb.bind(arbDirIndex, Arb.element(fileNamePool)) { d, f -> d to f },
)

private val arbContext: Arb<GenContext> = Arb.bind(
    Arb.list(arbSelector, 0..2), arbMemberFile,
) { selectors, memberFile -> GenContext(selectors, memberFile) }

private val arbPartition: Arb<GenPartition> = Arb.list(arbContext, 1..3).map { GenPartition(it) }
private val arbScenario: Arb<List<GenPartition>> = Arb.list(arbPartition, 1..3)

private val arbQueryFile: Arb<Pair<Int, String>> = Arb.bind(arbDirIndex, Arb.element(fileNamePool)) { d, f -> d to f }
private val arbQueries: Arb<List<Pair<Int, String>>> = Arb.list(arbQueryFile, 5..12)

// endregion
