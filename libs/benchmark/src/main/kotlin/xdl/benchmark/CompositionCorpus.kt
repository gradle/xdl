package xdl.benchmark

import xdl.eval.NamedSchema

/**
 * The corpus of `CompositionBenchmark`: one schema with a `[String: Dep]` map, defaults contributors, and a
 * configuration that reads the composed map. The rules of each contributor write a part of every entry of the map. The
 * composition merges the contributions of an entry per key and per leaf of `Dep`
 * (`docs/specs/composable-defaults-spec.md` §6.4 and §7).
 *
 * At one layer with no authority order, as the benchmark composes them, the contributors compose with no poison and
 * no error. The contributors that write one leaf agree ([contributorSource]), and the dedup of agreeing points keeps
 * one of them (`dedupeAgreeing` in `ContainerCellComposer`). The contributors that write different leaves merge. The
 * benchmark then measures the dedup and the merge, and not the path of a poison.
 */
object CompositionCorpus {

    data class Corpus(
        val schema: NamedSchema,
        val contributors: List<Contributor>,
        val configDocumentName: String,
        val configSource: String,
    )

    /** The document of a defaults contributor, a `host { defaults [ … ] }` document that stands for a plugin. */
    data class Contributor(val documentName: String, val source: String)

    /** The number of leaves of `Dep`, one for each arm of [leafBody]. */
    private const val LEAVES = 4

    private val SCHEMA_SOURCE = """
        package bench
        record Dep {
          group: String?
          version: String?
          exclusions: [String]?
          config: [String: String]?
        }
        root Build {
          build {
            libs: [String: Dep]?
          }
        }
        root Host {
          host {
            defaults: [default]?
          }
        }
    """.trimIndent()

    /**
     * The corpus of [contributorCount] contributors over a map of [keyCount] entries.
     *
     * @throws IllegalArgumentException when [contributorCount] or [keyCount] is less than 1.
     */
    fun generate(contributorCount: Int, keyCount: Int): Corpus {
        require(contributorCount >= 1) { "contributorCount must be >= 1" }
        require(keyCount >= 1) { "keyCount must be >= 1" }
        val contributors = (0 until contributorCount).map { i ->
            Contributor("com.bench.plugin$i", contributorSource(i, keyCount))
        }
        // Nothing is written in the root body of the configuration, so that the composed map takes no contribution of
        // it.
        return Corpus(
            schema = NamedSchema("bench.xdls", SCHEMA_SOURCE),
            contributors = contributors,
            configDocumentName = "build.gradle.xdl",
            configSource = "build { }\n",
        )
    }

    /**
     * The document of contributor [i], in which leaf `i % LEAVES` of each of [keyCount] entries is written. Two
     * contributors that write one leaf agree, since the value of a leaf depends only on the leaf and the key.
     */
    private fun contributorSource(i: Int, keyCount: Int): String {
        val leaf = i % LEAVES
        val sb = StringBuilder(64 + keyCount * 48)
        sb.append("host {\n  defaults [\n    build {\n      libs {\n")
        for (j in 0 until keyCount) {
            sb.append("        put [k").append(j).append(": { ").append(leafBody(leaf, j)).append(" }]\n")
        }
        sb.append("      }\n    }\n  ]\n}\n")
        return sb.toString()
    }

    private fun leafBody(leaf: Int, j: Int): String = when (leaf) {
        0 -> "group \"g$j\""
        1 -> "version \"v$j\""
        2 -> "exclusions { append [\"e$j\"] }"
        else -> "config { put [c$j: \"cv$j\"] }"
    }
}
