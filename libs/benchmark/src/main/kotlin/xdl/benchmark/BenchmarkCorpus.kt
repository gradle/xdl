package xdl.benchmark

import xdl.eval.NamedSchema

/**
 * The corpus of `EvaluationBenchmark`: schemas, each in a different package, and configurations, each valid against one
 * of them.
 */
object BenchmarkCorpus {

    /** A configuration of the corpus, whose [documentName] is the name of its document in each diagnostic. */
    data class ConfigSource(val documentName: String, val source: String)

    data class Corpus(val schemas: List<NamedSchema>, val configs: List<ConfigSource>)

    /** The number of shapes of a configuration ([configSource]), each of a fixed line count between 5 and 15. */
    private const val SHAPES = 6

    /**
     * The corpus of [schemaCount] schemas and [configCount] configurations. Two calls with the same counts return the
     * same texts, so that two runs of a benchmark measure the same inputs.
     *
     * @throws IllegalArgumentException when [schemaCount] is less than 1 or [configCount] is negative.
     */
    fun generate(schemaCount: Int, configCount: Int): Corpus {
        require(schemaCount >= 1) { "schemaCount must be >= 1, was $schemaCount" }
        require(configCount >= 0) { "configCount must be >= 0, was $configCount" }
        val schemas = (0 until schemaCount).map { i ->
            NamedSchema(documentName = "bench-schema-$i.xdls", source = schemaSource(i))
        }
        val configs = (0 until configCount).map { c ->
            ConfigSource(documentName = "config-$c.xdl", source = configSource(c, schemaCount))
        }
        return Corpus(schemas, configs)
    }

    /**
     * The schema at [index], in the package `bench.p<index>`, with no import. Beyond its properties, it declares:
     *
     * - a union of `Symbol`, `String` and a record, whose branch the evaluator selects by the kind of the value;
     * - two traits on the root, one with the property `tier`, which merges into the root body;
     * - two extensions that apply to the root, one for a trait and one for the intersection of the two traits.
     *
     * With one record branch, the evaluator selects that branch for a block with no test of the block's keys.
     */
    fun schemaSource(index: Int): String = """
        package bench.p$index

        root App$index with Component$index & Reloadable$index {
          app$index {
            id: Int
            name: String
            enabled: Bool = true
            scale: Float?
            tags: [String]?
            limits: [String: Int]?
            primary: Dep$index
            meta: Meta$index?
          }
        }

        trait Component$index {
          tier: Int = 0
        }

        trait Reloadable$index

        extension Telemetry$index for Component$index {
          telemetry {
            endpoint: String
            sampleRate: Float = 1.0
          }
        }

        extension HotReload$index for Component$index & Reloadable$index {
          hotReload {
            reloadDelayMs: Int = 0
          }
        }

        type Dep$index =
          Symbol |
          String |
          Coord$index

        record Coord$index {
          group: String
          artifact: String
          version: String = "latest"
        }

        record Meta$index {
          owner: String
          priority: Int = 0
        }
    """.trimIndent() + "\n"

    /**
     * The configuration at index [configIndex] of the corpus. Each schema has a configuration of every shape when the
     * corpus holds at least [SHAPES] configurations per schema.
     *
     * @throws ArithmeticException when [schemaCount] is 0.
     */
    fun configSource(configIndex: Int, schemaCount: Int): String {
        val c = configIndex
        val schema = configIndex % schemaCount
        val shape = (configIndex / schemaCount) % SHAPES

        // Every shape writes `id`, whose value is `c`, so that no two configurations have the same text.
        val id = "  id $c"
        val name = "  name \"app-$c\""
        val enabled = "  enabled ${c % 2 == 0}"
        val scale = "  scale ${1 + c % 9}.${c % 10}"
        val tags = "  tags [\"t$c-a\", \"t$c-b\"]"
        val limits = "  limits [a$c: $c, b$c: $c]"
        val primarySymbol = "  primary :ref$c"
        val primaryString = "  primary \"g$c:a$c:v$c\""
        val primaryRecord = "  primary {\n    group \"g$c\"\n    artifact \"a$c\"\n  }"
        val meta = "  meta {\n    owner \"owner$c\"\n  }"
        val telemetry = "  telemetry {\n    endpoint \"e$c\"\n  }"
        val telemetryFull = "  telemetry {\n    endpoint \"e$c\"\n    sampleRate 0.${c % 10}\n  }"
        val hotReload = "  hotReload {\n    reloadDelayMs ${c % 500}\n  }"
        val hotReloadEmpty = "  hotReload {\n  }"

        val body = when (shape) {
            // 8 lines, activating `telemetry`.
            0 -> listOf(id, name, primarySymbol, telemetry)
            // 9 lines, activating `hotReload`.
            1 -> listOf(id, name, enabled, primaryString, hotReload)
            // 7 lines, leaving both applicable extensions inactive.
            2 -> listOf(id, name, scale, tags, primarySymbol)
            // 12 lines, activating `telemetry` with both its properties, and writing the nested record `meta`.
            3 -> listOf(id, name, primarySymbol, meta, telemetryFull)
            // 11 lines, activating `hotReload` with an empty body, whose property takes its default.
            4 -> listOf(id, name, enabled, scale, tags, limits, primarySymbol, hotReloadEmpty)
            // 15 lines, activating both extensions, and giving `primary` the record branch of its union.
            else -> listOf(id, name, enabled, primaryRecord, telemetry, hotReload)
        }

        return buildString {
            append("app$schema {\n")
            for (statement in body) {
                append(statement)
                append('\n')
            }
            append("}\n")
        }
    }
}
