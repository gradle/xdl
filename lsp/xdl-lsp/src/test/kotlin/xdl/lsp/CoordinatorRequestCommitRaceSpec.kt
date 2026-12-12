package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import xdl.lsp.support.buildManifest
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * A request that reads the defaults of a context on its own thread (`contextCachedDefaultsFor` in `Coordinator.kt`)
 * while a manifest commit runs on the writer. The answer is the resolution of one context, from before or after the
 * commit and never a mix of the two, and the request throws nothing.
 *
 * [Coordinator.contextResolutionHook] parks the request thread at the start of the resolution, and the test commits a
 * manifest before it releases the thread.
 */
class CoordinatorRequestCommitRaceSpec : FunSpec({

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

    /** The stand-in for the Gradle bootstrap schema (see [xdl.lsp.support.writeSchemaFiles]). */
    val bootstrap = """
        root PluginDescriptor {
          plugin {
            defaults: [default]?
          }
        }
    """.trimIndent() + "\n"

    fun pluginDefault(version: String) =
        PluginDefault("com.example.plugin", "defaults [\n  javaLib { version \"$version\" }\n]", emptyList())

    fun hoverText(hover: org.eclipse.lsp4j.Hover?): String =
        hover?.contents?.let { if (it.isRight) it.right.value else "" } ?: ""

    /**
     * The latches `(paused, release)` of a pause of the thread [threadName]. Arms [Coordinator.contextResolutionHook]
     * to park the first resolution on that thread until `release` counts down, and to count `paused` down when it
     * parks. The hook checks the thread and disarms itself, since the writer reaches it too, and a parked writer would
     * deadlock the commit of the test.
     */
    fun armPause(fx: xdl.lsp.support.CoordinatorFixture, threadName: String): Pair<CountDownLatch, CountDownLatch> {
        val paused = CountDownLatch(1)
        val release = CountDownLatch(1)
        fx.coordinator.contextResolutionHook = {
            if (Thread.currentThread().name == threadName) {
                fx.coordinator.contextResolutionHook = null
                paused.countDown()
                release.await(20, TimeUnit.SECONDS)
            }
        }
        return paused to release
    }

    test("a hover parked inside the defaults resolution answers from ONE resolution when a manifest commit lands in the window") {
        val (fx, ws) = fixtureWithSchema(schema, listOf(pluginDefault("17")), bootstrap = bootstrap)
        val schemaFile = File(ws, "schemas/s.xdls")
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        // The plugin-layer default shows in the section "Defaults in effect" of the head's hover. That section is
        // computed from one `DefaultsResolution`, so it shows whether an answer comes from one resolution. A property
        // hover does not, since it reads its value from the cached tree.
        withClue("fixture sanity") {
            hoverText(fx.coordinator.computeHover(appUri, Position(0, 3))) shouldContain "`version = \"17\"`"
        }

        val (paused, release) = armPause(fx, "race-hover")
        val answer = AtomicReference("")
        val requester = thread(isDaemon = true, name = "race-hover") {
            answer.set(hoverText(fx.coordinator.computeHover(appUri, Position(0, 3))))
        }
        try {
            check(paused.await(20, TimeUnit.SECONDS)) { "the hover never reached the resolution window" }

            // A commit inside the window of the parked request. It changes only the value of the plugin layer, so
            // the two answers that come from one resolution differ in one token.
            fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile, listOf(pluginDefault("18")))))
            fx.awaitIdle()
        } finally {
            release.countDown()
            requester.join(20_000)
        }
        requester.isAlive shouldBe false

        // The answer is the resolution from before the commit, by the fingerprint of `contextCachedDefaultsFor`. The
        // assertion is that the answer names one plugin-layer value, and not both.
        withClue("the hover must answer from a single resolution, not a mix: ${answer.get()}") {
            answer.get() shouldContain "`version = \"17\"`"
            answer.get() shouldNotContain "\"18\""
        }

        // The next request reads the committed defaults, and not the entry that the parked request stored.
        hoverText(fx.coordinator.computeHover(appUri, Position(0, 3))) shouldContain "`version = \"18\"`"
    }

    test("a resolution finishing after a manifest commit cannot resurrect the superseded overlay") {
        // The request is a find-references fan-out, which resolves the defaults as a hover does. It stores its
        // resolution after the commit has cleared the memo. A config opened afterwards reads the committed defaults,
        // and not that entry (see the fingerprint of `contextCachedDefaultsFor`).
        val (fx, ws) = fixtureWithSchema(schema, listOf(pluginDefault("17")), bootstrap = bootstrap)
        val schemaFile = File(ws, "schemas/s.xdls")
        val schemaUri = uriOf(schemaFile)
        File(ws, "a/build.gradle.xdl").apply { parentFile.mkdirs(); writeText("javaLib {\n  name \"a\"\n}\n") }
        // Only the schema is open, so the commit dispatches no evaluation, and only the parked request writes to the
        // memo after the clear.
        fx.openSchema(schemaUri, schemaFile.readText())
        fx.awaitIdle()

        val (paused, release) = armPause(fx, "race-writeback")
        val requester = thread(isDaemon = true, name = "race-writeback") {
            fx.coordinator.computeReferences(schemaUri, Position(8, 4), includeDeclaration = true)
        }
        try {
            check(paused.await(20, TimeUnit.SECONDS)) { "the fan-out never reached the resolution window" }
            fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile, listOf(pluginDefault("18")))))
            fx.awaitIdle()
        } finally {
            release.countDown()
            requester.join(20_000)
        }
        requester.isAlive shouldBe false

        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()
        withClue("a config opened after the storm must see the COMMITTED defaults") {
            val text = hoverText(fx.coordinator.computeHover(appUri, Position(0, 3)))
            text shouldContain "`version = \"18\"`"
            text shouldNotContain "\"17\""
        }
    }

    test("a references fan-out parked inside the defaults resolution still returns the complete, coherent answer") {
        val (fx, ws) = fixtureWithSchema(schema, listOf(pluginDefault("17")), bootstrap = bootstrap)
        val schemaFile = File(ws, "schemas/s.xdls")
        val schemaUri = uriOf(schemaFile)
        // Two closed scripts, which the fan-out evaluates against the defaults that it resolves on the request thread
        // (`claimedConfigsOnDisk`).
        val configA = File(ws, "a/build.gradle.xdl").apply { parentFile.mkdirs() }
        val configB = File(ws, "b/build.gradle.xdl").apply { parentFile.mkdirs() }
        configA.writeText("javaLib {\n  name \"a\"\n  version \"1\"\n}\n")
        configB.writeText("javaLib {\n  name \"b\"\n  version \"2\"\n}\n")
        fx.openSchema(schemaUri, schemaFile.readText())
        fx.awaitIdle()

        // On the declaration of `version`.
        val versionDecl = Position(8, 4)
        val baseline = fx.coordinator.computeReferences(schemaUri, versionDecl, includeDeclaration = true)
        withClue("fixture sanity: the fan-out reaches both closed disk configs") {
            baseline.map { it.uri }.toSet() shouldBe setOf(schemaUri, uriOf(configA), uriOf(configB))
        }

        val (paused, release) = armPause(fx, "race-references")
        val raced = AtomicReference<List<Location>>(emptyList())
        val requester = thread(isDaemon = true, name = "race-references") {
            raced.set(fx.coordinator.computeReferences(schemaUri, versionDecl, includeDeclaration = true))
        }
        try {
            check(paused.await(20, TimeUnit.SECONDS)) { "the fan-out never reached the resolution window" }
            fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile, listOf(pluginDefault("18")))))
            fx.awaitIdle()
        } finally {
            release.countDown()
            requester.join(20_000)
        }
        requester.isAlive shouldBe false

        // The commit changes only the plugin-layer value, so the occurrences are the same before and after it. A
        // fan-out that paired the defaults of one generation with the registry of another would lose occurrences.
        // A request that read half-cleared state would throw.
        withClue("a fan-out racing a commit must stay complete and coherent") {
            raced.get() shouldBe baseline
        }
    }
})
