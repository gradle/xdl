package xdl.benchmark

import xdl.eval.NamedSchema

/**
 * The corpus of `PresetBenchmark`: one schema, a host document that declares presets and an ambient rule, and the
 * configurations that invoke the presets, its usages. Each usage has a direct twin ([directSource]). The shape of the
 * corpus follows the example of `docs/specs/presets-spec.md` §0, with a `Host` root for the settings document and a
 * `name` leaf added.
 *
 * At `chainDepth > 0`, each preset starts a chain of references ([appendReferenceChain]). At `refineDepth > 0`, each
 * preset starts a chain of refinements ([appendRefinementChain]).
 *
 * Deliberate: the two depths do not combine. A preset would then start a chain of references and a chain of
 * refinements, and the benchmark would measure neither apart.
 */
object PresetCorpus {

    /** A configuration of the corpus, whose [documentName] is the name of its document in each diagnostic. */
    data class ConfigSource(val documentName: String, val source: String)

    data class Corpus(
        val schema: NamedSchema,
        val hostDocumentName: String,
        val hostSource: String,
        val usageConfigs: List<ConfigSource>,
        val directConfigs: List<ConfigSource>,
    )

    // region Names and values the documents share
    /**
     * The stride of the usages in which a literal `javaVersion` is written ([usageSource]), so that the benchmark
     * measures a literal that wins over a preset.
     */
    private const val OVERRIDE_STRIDE = 10

    private const val BASE_VERSION = 20

    /**
     * The base of the literal `javaVersion` of a usage ([effectiveJavaVersion]). With at most 880 presets, no such
     * literal equals the value of a preset ([presetJavaVersion]).
     */
    private const val OVERRIDE_VERSION_BASE = 900

    /** The `debug` that the ambient rule of the host sets, and that every direct twin writes. */
    private const val AMBIENT_DEBUG = false

    /** The name of the preset at index [i], `p<i>`, which is also the `name` it sets. */
    private fun presetName(i: Int): String = "p$i"

    /** The name of link [level] of the chain that the preset at index [i] starts, `p<i>_<level>`. */
    private fun linkName(i: Int, level: Int): String = "${presetName(i)}_$level"

    /** The `javaVersion` that the preset at index [i] sets, directly or in the last link of its chain. */
    private fun presetJavaVersion(i: Int): Int = BASE_VERSION + i
    // endregion

    // region Schemas
    /** The schema of the corpus at `chainDepth = 0`. */
    private val SCHEMA_SOURCE = """
        package bench.preset
        root Host {
          host {
            defaults: [default]?
            presets: [String: default]?
          }
        }
        root JavaLibrary {
          javaLib {
            javaVersion: Int = 11
            debug: Bool = true
            name: String = "lib"
          }
        }
    """.trimIndent() + "\n"

    /**
     * The schema of the corpus at a `chainDepth` of [depth]: [SCHEMA_SOURCE] with a property `chain` on `javaLib`, and
     * a record `ChainLink<k>` for each link. Each link but the last holds the next in its property `next`.
     *
     * Deliberate: each link has a different record type, and the chain is not one self-referential `ChainLink`. No
     * `chain` is written in a usage, so the records of its chain come only from defaults (`docs/specs/presets-spec.md`
     * §17.5). The evaluator does not materialize a self-referential record that is written only in defaults
     * ([xdl.eval.SchemaRegistry.isSelfReferentialRecord]), and the usage would then hold no chain.
     *
     * Deliberate: the text repeats [SCHEMA_SOURCE], and the two are not built by one function of the depth. The schema
     * at `chainDepth = 0` then stays [SCHEMA_SOURCE] as written, and no change to the chained schema changes it.
     */
    private fun chainedSchemaSource(depth: Int): String {
        val sb = StringBuilder(320 + depth * 64)
        sb.append(
            """
            package bench.preset
            root Host {
              host {
                defaults: [default]?
                presets: [String: default]?
              }
            }
            root JavaLibrary {
              javaLib {
                javaVersion: Int = 11
                debug: Bool = true
                name: String = "lib"
                chain: ChainLink1?
              }
            }
            """.trimIndent(),
        ).append('\n')
        for (level in 1..depth) {
            sb.append("record ChainLink").append(level).append(" {\n  javaVersion: Int = 11\n")
            if (level < depth) sb.append("  next: ChainLink").append(level + 1).append("?\n")
            sb.append("}\n")
        }
        return sb.toString()
    }
    // endregion

    /**
     * The corpus of [presetCount] presets and [usageCount] usages, which invoke each preset the same number of times.
     * [chainDepth] or [refineDepth] is the number of links of the chain that each preset starts, at most one of them
     * above 0.
     *
     * @throws IllegalArgumentException when:
     *   - [presetCount] or [usageCount] is less than 1;
     *   - [usageCount] is not a multiple of [presetCount];
     *   - a depth is negative, or both depths are above 0.
     */
    fun generate(presetCount: Int, usageCount: Int, chainDepth: Int = 0, refineDepth: Int = 0): Corpus {
        require(presetCount >= 1) { "presetCount must be >= 1, was $presetCount" }
        require(usageCount >= 1) { "usageCount must be >= 1, was $usageCount" }
        require(usageCount % presetCount == 0) {
            "usageCount ($usageCount) must be an exact multiple of presetCount ($presetCount) " +
                "for an even round-robin split"
        }
        require(chainDepth >= 0) { "chainDepth must be >= 0, was $chainDepth" }
        require(refineDepth >= 0) { "refineDepth must be >= 0, was $refineDepth" }
        require(chainDepth == 0 || refineDepth == 0) {
            "chainDepth ($chainDepth) and refineDepth ($refineDepth) are mutually exclusive — see this class's KDoc"
        }
        val usageConfigs = (0 until usageCount).map { c -> ConfigSource("usage-$c.xdl", usageSource(c, presetCount, chainDepth)) }
        val directConfigs = (0 until usageCount).map { c -> ConfigSource("direct-$c.xdl", directSource(c, presetCount, chainDepth)) }
        return Corpus(
            schema = NamedSchema("preset-bench.xdls", if (chainDepth == 0) SCHEMA_SOURCE else chainedSchemaSource(chainDepth)),
            hostDocumentName = "settings.gradle.xdl",
            hostSource = hostSource(presetCount, chainDepth, refineDepth),
            usageConfigs = usageConfigs,
            directConfigs = directConfigs,
        )
    }

    // region Host document
    /**
     * The host document, which declares [presetCount] presets over `javaLib`, the links of their chains, and one
     * ambient rule. The ambient rule sets `debug`, which no preset sets. The environment that an invocation merges
     * then holds cells of both (`PresetActivation.mergedEnvironment` in `:xdl-defaults`).
     */
    private fun hostSource(presetCount: Int, chainDepth: Int, refineDepth: Int): String {
        val sb = StringBuilder(64 + presetCount * 48 * (chainDepth + refineDepth + 1))
        sb.append("host {\n  presets [\n")
        for (i in 0 until presetCount) {
            when {
                refineDepth > 0 -> appendRefinementChain(sb, i, refineDepth)
                chainDepth > 0 -> appendReferenceChain(sb, i, chainDepth)
                else -> appendFlatPreset(sb, i)
            }
        }
        sb.append("  ]\n  defaults [\n    javaLib { debug $AMBIENT_DEBUG }\n  ]\n}\n")
        return sb.toString()
    }

    private fun appendFlatPreset(sb: StringBuilder, i: Int) {
        sb.append("    ${presetName(i)}: javaLib { javaVersion ${presetJavaVersion(i)}  name \"${presetName(i)}\" }\n")
    }

    /**
     * Appends the preset `p<i>` at index [i], and the chain of [depth] references that it starts, `p<i>_1` to
     * `p<i>_<depth>` (`docs/specs/presets-spec.md` §14). `p<i>` sets `name`, and only the last link sets
     * `javaVersion`. A usage then has the value of its preset only when every link composed.
     */
    private fun appendReferenceChain(sb: StringBuilder, i: Int, depth: Int) {
        sb.append("    ${presetName(i)}: javaLib { chain ${linkName(i, 1)} {}  name \"${presetName(i)}\" }\n")
        for (level in 1..depth) {
            sb.append("    ${linkName(i, level)}: ChainLink$level { ")
            if (level < depth) {
                sb.append("next ${linkName(i, level + 1)} {} ")
            } else {
                sb.append("javaVersion ${presetJavaVersion(i)} ")
            }
            sb.append("}\n")
        }
    }

    /**
     * Appends the preset `p<i>` at index [i], and the chain of [depth] refinements that it starts, `p<i>_1` to
     * `p<i>_<depth>` (`docs/specs/presets-spec.md` §17.3). The head of each rule names the next link, and only the
     * last names `javaLib`. `p<i>` sets `name`, the last link sets `javaVersion`, and the links between have empty
     * bodies. A usage then has the value of its preset only when the inherited plane (§17.2) of every link composed.
     *
     * The corpus keeps [SCHEMA_SOURCE] at every `refineDepth`, since a refined head resolves to the scope of its base
     * (§17.3).
     */
    private fun appendRefinementChain(sb: StringBuilder, i: Int, depth: Int) {
        sb.append("    ${presetName(i)}: ${linkName(i, 1)} { name \"${presetName(i)}\" }\n")
        for (level in 1..depth) {
            sb.append("    ${linkName(i, level)}: ")
            if (level < depth) {
                sb.append("${linkName(i, level + 1)} { }\n")
            } else {
                sb.append("javaLib { javaVersion ${presetJavaVersion(i)} }\n")
            }
        }
    }
    // endregion

    // region Usages and their direct twins
    /** The effective `javaVersion` of the usage at index [c] of preset [presetIndex], at `chainDepth = 0`. */
    private fun effectiveJavaVersion(c: Int, presetIndex: Int): Int =
        if (isOverridden(c)) OVERRIDE_VERSION_BASE + c else presetJavaVersion(presetIndex)

    /** Whether the usage at index [c] writes a literal `javaVersion` at `chainDepth = 0`. */
    private fun isOverridden(c: Int): Boolean = c % OVERRIDE_STRIDE == 0

    private fun presetIndexOf(c: Int, presetCount: Int): Int = c % presetCount

    /**
     * The usage at index [c], an invocation of its preset `p<i>`. At `chainDepth = 0`, a literal `javaVersion` is
     * written in it when [isOverridden] holds. Its text does not depend on `refineDepth`, since a literal of the
     * configuration wins over a refined layer as over a flat one.
     *
     * Deliberate: at `chainDepth > 0`, no literal is written in a usage, not even one written into the chain
     * (`chain { javaVersion X }`). The chain of its effective definition then comes only from the presets.
     */
    private fun usageSource(c: Int, presetCount: Int, chainDepth: Int): String {
        val i = presetIndexOf(c, presetCount)
        val preset = presetName(i)
        if (chainDepth > 0) return "$preset {}\n"
        return if (isOverridden(c)) {
            "$preset {\n  javaVersion ${effectiveJavaVersion(c, i)}\n}\n"
        } else {
            "$preset {}\n"
        }
    }

    /**
     * The direct twin of the usage at index [c], a configuration of `javaLib` with no invocation, whose effective
     * definition is the usage's, apart from provenance. At `chainDepth = 0` every leaf is written in it. At
     * `chainDepth > 0` the records of the chain are written in it ([nestedChainLiteral]). It leaves the other
     * `javaVersion`s to their schema default, as the usage does.
     */
    private fun directSource(c: Int, presetCount: Int, chainDepth: Int): String {
        val i = presetIndexOf(c, presetCount)
        if (chainDepth > 0) {
            val chainLiteral = nestedChainLiteral(presetJavaVersion(i), chainDepth)
            return "javaLib {\n  chain $chainLiteral\n  debug $AMBIENT_DEBUG\n  name \"${presetName(i)}\"\n}\n"
        }
        val javaVersion = effectiveJavaVersion(c, i)
        return "javaLib {\n  javaVersion $javaVersion\n  debug $AMBIENT_DEBUG\n  name \"${presetName(i)}\"\n}\n"
    }

    /**
     * The block to which a chain of [depth] references composes when its last link sets `javaVersion` to [value],
     * written with no reference.
     */
    private fun nestedChainLiteral(value: Int, depth: Int): String {
        var inner = "{ javaVersion $value }"
        repeat(depth - 1) { inner = "{ next $inner }" }
        return inner
    }
    // endregion
}
