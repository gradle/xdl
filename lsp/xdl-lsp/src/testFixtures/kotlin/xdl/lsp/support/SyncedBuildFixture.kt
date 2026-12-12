package xdl.lsp.support

import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentItem
import xdl.eval.SchemaRegistry
import xdl.lsp.ContextManifest
import xdl.lsp.ContextSet
import xdl.lsp.Coordinator
import xdl.lsp.Diagnostics
import xdl.lsp.DiagnosticsPublisher
import xdl.lsp.DocumentPool
import xdl.lsp.DocumentStore
import xdl.lsp.FileSelector
import xdl.lsp.MultiverseLoader
import xdl.lsp.Positions
import xdl.lsp.internal.Uris
import xdl.text.SourceMap
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CompletableFuture

/**
 * The output of a sync of a Gradle build, read as the server reads it, with the server's coordinator driven in process
 * over it. It is for a test of another module, which cannot call the internal declarations of the server that the
 * fixture wraps. Its surface uses only public types, and its nested types copy the fields of internal types that such
 * a test asserts on.
 *
 * A test makes it with [load] after the sync. [commit] commits its universes as the server commits the manifests of a
 * sync, and the other members read what the coordinator then holds.
 *
 * Deliberate: the fixture wraps internal declarations, such as [MultiverseLoader], [ContextSet] and [Coordinator],
 * rather than make them public. A public declaration is open to every module that depends on `:xdl-lsp`, and only
 * tests of other modules need these.
 */
class SyncedBuildFixture private constructor(
    private val manifests: List<ContextManifest>,
    /** The warnings of [MultiverseLoader.loadUniverses] for the build. */
    val warnings: List<String>,
) : AutoCloseable {

    /** A universe of the sync, with the fields of its [ContextManifest] that a test asserts on. */
    data class Universe(val id: String, val kind: String, val selectors: List<Selector>, val members: List<Member>)

    /** A selector of a universe, a copy of [FileSelector] with its cases and their fields. */
    sealed interface Selector {
        data class ConfigScripts(val rootDir: Path) : Selector

        data class SchemaSources(val dir: Path, val globs: List<String>) : Selector
    }

    /** A schema member of a universe, a copy of [xdl.lsp.MemberRef]. */
    data class Member(val uri: String, val readOnly: Boolean)

    val universes: List<Universe> = manifests.map { manifest ->
        Universe(
            id = manifest.id,
            kind = manifest.kind,
            selectors = manifest.selectors.map { selector ->
                when (selector) {
                    is FileSelector.ConfigScripts -> Selector.ConfigScripts(selector.rootDir)
                    is FileSelector.SchemaSources -> Selector.SchemaSources(selector.dir, selector.globs)
                }
            },
            members = manifest.members.map { Member(it.uri, it.readOnly) },
        )
    }

    private val client = InProcessClient()
    private val pool = DocumentPool()
    private val contexts = ContextSet(pool)
    private val coordinator = Coordinator(DocumentStore(), pool, contexts, DiagnosticsPublisher { client })

    /**
     * Commits the universes as the partition [partitionId], as the server commits the manifests of a sync
     * ([Coordinator.commitManifests]). The writer of the coordinator commits them, and [awaitIdle] waits for that.
     */
    fun commit(partitionId: String) = coordinator.commitManifests(partitionId, manifests)

    /** Whether the coordinator became idle within its default timeout ([Coordinator.awaitIdle]). */
    fun awaitIdle(): Boolean = coordinator.awaitIdle()

    /** The id of the context that [uri] routes to, a universe or the fallback ([ContextSet.home]). */
    fun homeOf(uri: String): String = contexts.home(uri).id

    /**
     * The registry of the universe [universeId].
     *
     * @throws NoSuchElementException when no context of the coordinator has the id [universeId], such as before the
     *   writer has run a [commit].
     */
    fun registryOf(universeId: String): SchemaRegistry = contexts.all().single { it.id == universeId }.universe.registry

    fun open(uri: String, text: String) = coordinator.onDidOpen(TextDocumentItem(uri, "xdl", 1, text))

    fun latestDiagnostics(uri: String): List<Diagnostic> = client.lastDiagnosticsFor(uri).orEmpty()

    /**
     * The answer to `textDocument/definition` at [position] of [uri], computed as the server computes it, after the
     * writer has run what was queued before the call ([Coordinator.afterQueuedWork]).
     *
     * @throws java.util.concurrent.ExecutionException when the request fails, as [Coordinator.afterQueuedWork] says,
     *   such as after [close].
     */
    fun definition(uri: String, position: Position): Location? =
        coordinator.afterQueuedWork { CompletableFuture.completedFuture(computeDefinition(uri, position)) }.get()

    override fun close() = coordinator.shutdown()

    companion object {

        /** The fixture over the latest manifest of a sync under [buildDir] ([MultiverseLoader.loadUniverses]). */
        fun load(buildDir: File): SyncedBuildFixture {
            val warnings = mutableListOf<String>()
            val manifests = MultiverseLoader.loadUniverses(buildDir.toPath()) { warnings += it }.universes
            return SyncedBuildFixture(manifests, warnings)
        }

        fun uriOf(file: File): String = Uris.toUri(file.toPath())

        fun messageText(diagnostic: Diagnostic): String = Diagnostics.messageText(diagnostic)

        /** The LSP position of the UTF-16 [offset] in [text]. */
        fun positionOf(text: String, offset: Int): Position =
            Positions.toLspPosition(SourceMap.build(text).resolve(offset))
    }
}
