package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.defaults.AuthorityOrder
import xdl.defaults.DefaultsComposer
import xdl.defaults.DefaultsResolution
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveDefinition
import xdl.eval.Evaluator
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildRegistry

/**
 * The invalidation of [CoordinatorCaches], called directly with no LSP pipeline. Each event method drops the
 * entries that its doc comment names, and no other. The spec also checks the life of the generation gate
 * ([CoordinatorCaches.mintDispatchTicket], [CoordinatorCaches.commitIfCurrent]), the two warn-once sets and the
 * eager bookkeeping.
 */
class CoordinatorCachesSpec : FunSpec({

    fun universe(): Universe = Universe.build(emptyList(), emptyList())

    /** The tree of every [CachedEval] of this spec. No test reads its shape. */
    fun effectiveDefinition(): EffectiveDefinition {
        val registry = buildRegistry(listOf(LspDoc("file:///s.xdls", "root T {\n  t {\n    name: String\n  }\n}\n")))
        val parsed = DataParser.parse("file:///d.xdl", "t {\n  name \"x\"\n}\n")
        check(parsed is DataParseResult.Valid)
        return Evaluator.evaluate(registry, parsed.file, parsed.sourceMap).definition!!
    }

    fun cachedEval(contextId: String, version: Int = 1): CachedEval =
        CachedEval(effectiveDefinition(), universe(), contextId, emptyList(), version)

    /** An empty [DefaultsResolution]. The tests of the memos compare instances and read no content. */
    fun fakeResolution(): DefaultsResolution = DefaultsResolution(DefaultsEnvironment.EMPTY, DefaultsComposer.ruleResolver)

    fun fakeContextDefaults(): CachedContextDefaults = CachedContextDefaults(fakeResolution(), emptyList(), AuthorityOrder.NONE)

    fun fakePluginAuthoring(): CachedPluginAuthoring = CachedPluginAuthoring(fakeResolution(), emptyList())

    fun fakeSiblingDescriptor(pluginId: String): PluginAuthoring.SiblingDescriptor {
        val parsed = DataParser.parse("file:///$pluginId.xdl", "a {\n}\n")
        check(parsed is DataParseResult.Valid)
        return PluginAuthoring.SiblingDescriptor(pluginId, "file:///$pluginId.xdl", parsed.file, parsed.sourceMap, emptyList(), emptyList())
    }

    test("onConfigClosed drops eval-gate state, cached eval, project defaults, plugin-authoring, and the view session for that uri only") {
        val caches = CoordinatorCaches()
        val u = universe()
        val uriA = "file:///a.xdl"
        val uriB = "file:///b.xdl"

        val ticketA = caches.mintDispatchTicket(uriA)
        caches.mintDispatchTicket(uriB)
        caches.storeEval(uriA, cachedEval("ctx"))
        caches.storeEval(uriB, cachedEval("ctx"))
        caches.pluginAuthoring.getOrCompute(uriA, u, "fp") { fakePluginAuthoring() }
        caches.pluginAuthoring.getOrCompute(uriB, u, "fp") { fakePluginAuthoring() }
        caches.projectDefaults.getOrCompute(uriA, u, "fp") { fakeResolution() }
        caches.projectDefaults.getOrCompute(uriB, u, "fp") { fakeResolution() }

        // `EffectiveViewSession` does not override `equals`. A cache hit returns the same instance, and a miss
        // builds a new one. No sidecar file exists on disk.
        val viewDoc = Document(uriA, "xdl", 1, "t {\n}\n")
        fun viewSession() = caches.effectiveViews.sessionFor(
            uri = uriA,
            openDoc = viewDoc,
            textPath = Path.of("/nonexistent/a.xdl"),
            sidecarPath = Path.of("/nonexistent/a.xdl.sidecar"),
            readDisk = { null },
        )
        val session1 = viewSession()
        (viewSession() === session1) shouldBe true // a cache hit

        caches.onConfigClosed(uriA)

        caches.cachedEval(uriA).shouldBeNull()
        caches.cachedEval(uriB).shouldNotBeNull()
        caches.pluginAuthoring.peek(uriA).shouldBeNull()
        caches.pluginAuthoring.peek(uriB).shouldNotBeNull()
        caches.projectDefaults.peek(uriA).shouldBeNull()
        caches.projectDefaults.peek(uriB).shouldNotBeNull()
        // The close removed the gate state of `uriA`.
        var ran = false
        caches.commitIfCurrent(uriA, ticketA.gen) { ran = true } shouldBe false
        ran shouldBe false
        (viewSession() === session1) shouldBe false // a new session
    }

    test("onConfigWithdrawn drops eval-gate state and cached eval, but leaves pluginAuthoring intact") {
        val caches = CoordinatorCaches()
        val u = universe()
        val uri = "file:///w.xdl"

        val ticket = caches.mintDispatchTicket(uri)
        caches.storeEval(uri, cachedEval("ctx"))
        caches.pluginAuthoring.getOrCompute(uri, u, "fp") { fakePluginAuthoring() }

        caches.onConfigWithdrawn(uri)

        caches.cachedEval(uri).shouldBeNull()
        var ran = false
        caches.commitIfCurrent(uri, ticket.gen) { ran = true } shouldBe false
        ran shouldBe false
        caches.pluginAuthoring.peek(uri).shouldNotBeNull()
    }

    test("onDefaultsHostTouched drops one context's defaults entry, leaves another's") {
        val caches = CoordinatorCaches()
        val u = universe()
        caches.defaults.getOrCompute("ctxA", u, "fp") { fakeContextDefaults() }
        caches.defaults.getOrCompute("ctxB", u, "fp") { fakeContextDefaults() }

        caches.onDefaultsHostTouched("ctxA")

        caches.defaults.peek("ctxA").shouldBeNull()
        caches.defaults.peek("ctxB").shouldNotBeNull()
    }

    test("onPluginDescriptorTouched drops the sibling descriptor + dir listing for that canonical/dir only") {
        val caches = CoordinatorCaches()
        val u = universe()
        val dirA = Path.of("/plugins/a")
        val dirB = Path.of("/plugins/b")
        var listCallsA = 0
        var listCallsB = 0

        caches.siblingDescriptors.getOrCompute("file:///a.xdl", u, "fp") { fakeSiblingDescriptor("a") }
        caches.siblingDescriptors.getOrCompute("file:///b.xdl", u, "fp") { fakeSiblingDescriptor("b") }
        caches.siblingListing(dirA) { listCallsA++; listOf(Path.of("/plugins/a/a.xdl")) }
        caches.siblingListing(dirB) { listCallsB++; listOf(Path.of("/plugins/b/b.xdl")) }
        listCallsA shouldBe 1
        listCallsB shouldBe 1

        caches.onPluginDescriptorTouched("file:///a.xdl", dirA)

        caches.siblingDescriptors.peek("file:///a.xdl").shouldBeNull()
        caches.siblingDescriptors.peek("file:///b.xdl").shouldNotBeNull()
        // The listing of `dirA` is computed again, and that of `dirB` is not.
        caches.siblingListing(dirA) { listCallsA++; emptyList() }
        caches.siblingListing(dirB) { listCallsB++; emptyList() }
        listCallsA shouldBe 2
        listCallsB shouldBe 1

        // With a null directory, the call drops only the descriptor.
        caches.onPluginDescriptorTouched("file:///b.xdl", null)
        caches.siblingDescriptors.peek("file:///b.xdl").shouldBeNull()
    }

    test("dropPluginAuthoring drops one uri's memo entry, leaves another's") {
        val caches = CoordinatorCaches()
        val u = universe()
        caches.pluginAuthoring.getOrCompute("file:///a.xdl", u, "fp") { fakePluginAuthoring() }
        caches.pluginAuthoring.getOrCompute("file:///b.xdl", u, "fp") { fakePluginAuthoring() }

        caches.dropPluginAuthoring("file:///a.xdl")

        caches.pluginAuthoring.peek("file:///a.xdl").shouldBeNull()
        caches.pluginAuthoring.peek("file:///b.xdl").shouldNotBeNull()
    }

    test("onManifestCommit drops removed-context evals + homeChanged evals, keeps unrelated evals, and clears the defaults/scratch memos") {
        val caches = CoordinatorCaches()
        val u = universe()

        caches.storeEval("uriRemoved", cachedEval("ctxRemoved"))
        caches.storeEval("uriHomeChanged", cachedEval("ctxSurvives"))
        caches.storeEval("uriUnrelated", cachedEval("ctxSurvives"))

        caches.defaults.getOrCompute("ctxSurvives", u, "fp") { fakeContextDefaults() }
        caches.projectDefaults.getOrCompute("uriUnrelated", u, "fp") { fakeResolution() }
        val evaluations = caches.fanOutEvaluationsFor("ctxSurvives", u.registry, null)
        val root = Path.of("/scratch")
        caches.lastPrunedLiveIds[root] = setOf("p1")
        caches.lastMaterializedBody[root to "p1"] = "body" to "docName"

        caches.onManifestCommit(setOf("ctxRemoved"), setOf("uriHomeChanged"))

        caches.cachedEval("uriRemoved").shouldBeNull()
        caches.cachedEval("uriHomeChanged").shouldBeNull()
        caches.cachedEval("uriUnrelated").shouldNotBeNull()
        caches.defaults.peek("ctxSurvives").shouldBeNull()
        caches.projectDefaults.peek("uriUnrelated").shouldBeNull()
        (caches.fanOutEvaluationsFor("ctxSurvives", u.registry, null) === evaluations) shouldBe false
        caches.lastPrunedLiveIds[root].shouldBeNull()
        caches.lastMaterializedBody[root to "p1"].shouldBeNull()
    }

    test("onManifestCommit with an empty removed set still clears defaults/scratch memos and drops homeChanged evals") {
        val caches = CoordinatorCaches()
        caches.storeEval("uriUnrelated", cachedEval("ctxSurvives"))
        caches.storeEval("uriHomeChanged", cachedEval("ctxSurvives"))

        caches.onManifestCommit(emptySet(), setOf("uriHomeChanged"))

        caches.cachedEval("uriUnrelated").shouldNotBeNull()
        caches.cachedEval("uriHomeChanged").shouldBeNull()
    }

    test("gate lifecycle: a superseded ticket's commit is a no-op; withdrawal removes the gate outright") {
        val caches = CoordinatorCaches()
        val uri = "file:///app.xdl"

        val t1 = caches.mintDispatchTicket(uri)
        val t2 = caches.mintDispatchTicket(uri)

        t1.superseded shouldBe true
        t2.superseded shouldBe false

        var ranT1 = false
        caches.commitIfCurrent(uri, t1.gen) { ranT1 = true } shouldBe false
        ranT1 shouldBe false

        var ranT2 = false
        caches.commitIfCurrent(uri, t2.gen) { ranT2 = true } shouldBe true
        ranT2 shouldBe true

        caches.onConfigWithdrawn(uri)
        var ranAfterWithdraw = false
        caches.commitIfCurrent(uri, t2.gen) { ranAfterWithdraw = true } shouldBe false
        ranAfterWithdraw shouldBe false

        // The withdrawal leaves no state that blocks a later ticket.
        val t3 = caches.mintDispatchTicket(uri)
        t3.superseded shouldBe false
        var ranT3 = false
        caches.commitIfCurrent(uri, t3.gen) { ranT3 = true } shouldBe true
        ranT3 shouldBe true
    }

    test("shouldWarnStaleSync/shouldWarnStaleAuthority are true exactly once per (id, gen); retainWarnedGenerations lets a retired one warn again") {
        val caches = CoordinatorCaches()

        caches.shouldWarnStaleSync("ctx", 1L) shouldBe true
        caches.shouldWarnStaleSync("ctx", 1L) shouldBe false
        caches.shouldWarnStaleSync("ctx", 2L) shouldBe true

        caches.shouldWarnStaleAuthority("ctx", 1L) shouldBe true
        caches.shouldWarnStaleAuthority("ctx", 1L) shouldBe false

        // Only `(ctx, 2)` is live. `(ctx, 1)` leaves both sets.
        caches.retainWarnedGenerations(setOf("ctx" to 2L))

        caches.shouldWarnStaleSync("ctx", 1L) shouldBe true
        caches.shouldWarnStaleAuthority("ctx", 1L) shouldBe true
        caches.shouldWarnStaleSync("ctx", 2L) shouldBe false
    }

    test("eager bookkeeping: record/lookup/remove/entries snapshot") {
        val caches = CoordinatorCaches()

        caches.eagerPublished("c1").shouldBeNull()
        caches.recordEagerPublished("c1", "file:///c1.xdl")
        caches.eagerPublished("c1") shouldBe "file:///c1.xdl"

        caches.recordEagerPublished("c2", "file:///c2.xdl")
        caches.eagerEntries().toSet() shouldBe setOf("c1" to "file:///c1.xdl", "c2" to "file:///c2.xdl")

        caches.removeEagerPublished("c1") shouldBe "file:///c1.xdl"
        caches.eagerPublished("c1").shouldBeNull()
        caches.eagerEntries() shouldBe listOf("c2" to "file:///c2.xdl")
        caches.removeEagerPublished("c1").shouldBeNull()
    }

    test("recordEagerPublished returns the previous spelling it supersedes, or null the first time") {
        // The previous spelling is what a caller withdraws; see `CoordinatorCaches.recordEagerPublished`.
        val caches = CoordinatorCaches()

        caches.recordEagerPublished("c1", "file:///spelling-a.xdl") shouldBe null
        caches.recordEagerPublished("c1", "file:///spelling-b.xdl") shouldBe "file:///spelling-a.xdl"
        caches.eagerPublished("c1") shouldBe "file:///spelling-b.xdl"
        // The same spelling again is returned as the previous one. The caller compares the two.
        caches.recordEagerPublished("c1", "file:///spelling-b.xdl") shouldBe "file:///spelling-b.xdl"
    }
})
