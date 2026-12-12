package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import xdl.lsp.support.uriOf
import java.io.File
import java.nio.file.Path

/**
 * A measurement of the start of the server, not a check. It times the first manifest commit of [Coordinator] over
 * generated workspaces of several sizes, for the choice of a parallel parse or a parallel build of the universes. It
 * runs only with `XDL_STARTUP_BENCH=true` in the environment, since a system property does not reach the forked test
 * JVM. It prints its table and writes it to `build/startup-scaling.md`.
 *
 * The figures are medians of warm runs in one JVM. A first start in a new process is about 5 to 10 times slower,
 * from compilation and class loading (measurement not recorded).
 *
 * Each size has N build-scripts universes, with S schemas and C configuration scripts each. Each universe has a
 * package of its own, so that `UniverseCache` shares no registry between them. Three variants run over one workspace
 * on disk:
 *
 * - `parse+build`: the pool starts empty, so the commit reads and parses each schema, then builds each universe;
 * - `build-only`: the schemas are in the pool already, so the commit only builds and publishes;
 * - `eager`: `parse+build`, then the evaluation of each closed configuration.
 *
 * The time of the parse is `parse+build` less `build-only`, and that of the evaluations is `eager` less
 * `parse+build`. The table also gives the number of distinct universes built.
 */
class StartupScalingSpec : FunSpec({
    val enabled = System.getenv("XDL_STARTUP_BENCH") == "true"

    fun schemaText(b: Int, i: Int): String =
        if (i == 0) "package bench.b$b\nroot App$b {\n  app$b {\n    version: Int\n  }\n}\n"
        else "package bench.b$b\nrecord R${b}_$i {\n  x: Int\n}\n"

    fun configText(b: Int) = "app$b {\n  version 17\n}\n"

    class Workspace(
        val manifests: List<ContextManifest>,
        val schemas: List<Pair<String, String>>, // (uri, text), for the `build-only` variant
        val schemaCount: Int,
        val configCount: Int,
    )

    fun buildWorkspace(ws: File, n: Int, s: Int, c: Int): Workspace {
        val manifests = ArrayList<ContextManifest>(n)
        val schemas = ArrayList<Pair<String, String>>()
        for (b in 0 until n) {
            val root = File(ws, "b$b").apply { mkdirs() }
            val members = ArrayList<MemberRef>()
            for (i in 0 until s) {
                val text = schemaText(b, i)
                val f = File(ws, "schemas/b$b/s$i.xdls").apply { parentFile.mkdirs(); writeText(text) }
                members += MemberRef(uriOf(f), readOnly = false)
                schemas += uriOf(f) to text
            }
            val configPaths = ArrayList<Path>()
            for (j in 0 until c) {
                val cf = File(root, "c$j.gradle.xdl").apply { writeText(configText(b)) }
                configPaths.add(cf.toPath())
            }
            manifests += ContextManifest(
                id = "build:b$b", displayName = "build b$b", kind = "buildScripts",
                selectors = listOf(FileSelector.ConfigScripts(root.toPath())),
                members = members,
                configScriptPaths = configPaths,
            )
        }
        return Workspace(manifests, schemas, n * s, n * c)
    }

    /** The time of one start over [w], in milliseconds, and the number of distinct universes built. */
    fun timeInit(w: Workspace, eager: Boolean, prePool: Boolean): Pair<Double, Int> {
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val coord = Coordinator(DocumentStore(), pool, contexts, DiagnosticsPublisher { null })
        coord.setEagerDiagnostics(eager)
        if (prePool) w.schemas.forEach { (u, t) -> pool.upsert(u, t) }
        val t0 = System.nanoTime()
        coord.commitManifests("bench", w.manifests)
        check(coord.awaitIdle(120_000)) { "init did not converge" }
        val ms = (System.nanoTime() - t0) / 1e6
        val builds = contexts.universeBuildCount()
        coord.shutdown()
        return ms to builds
    }

    fun median(xs: List<Double>) = xs.sorted()[xs.size / 2]

    test("startup scaling breakdown").config(enabled = enabled) {
        val scales = listOf(
            Triple(10, 3, 5),
            Triple(50, 3, 5),
            Triple(100, 3, 5),
            Triple(50, 10, 5),
            Triple(100, 10, 10),
        )
        val out = StringBuilder("\n=== P0 startup scaling (in-JVM, warm/median; cold ≈ 5-10× per fresh-JVM data) ===\n")
        out.append("| builds | schemas/b | configs/b | distinct builds | parse+build ms | build-only ms | eager ms | →parse ms | →config-eval ms |\n")
        out.append("|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n")
        for ((n, s, c) in scales) {
            val w = buildWorkspace(tempdir(), n, s, c)
            repeat(1) { timeInit(w, false, false); timeInit(w, false, true); timeInit(w, true, false) } // warmup
            val full = ArrayList<Double>(); val buildOnly = ArrayList<Double>(); val eager = ArrayList<Double>()
            var distinct = 0
            repeat(3) {
                timeInit(w, false, false).let { full += it.first; distinct = it.second }
                buildOnly += timeInit(w, false, true).first
                eager += timeInit(w, true, false).first
            }
            val pf = median(full); val pb = median(buildOnly); val pe = median(eager)
            out.append(
                "| $n | $s | $c | $distinct | %.1f | %.1f | %.1f | %.1f | %.1f |\n"
                    .format(pf, pb, pe, pf - pb, pe - pf),
            )
        }
        println(out)
        runCatching { File("build/startup-scaling.md").apply { parentFile.mkdirs() }.writeText(out.toString()) }
    }
})
