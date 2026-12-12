package xdl.stablecontract

import java.io.File

/**
 * The entry points of the tool of the two checks of `@StableContract` (`docs/specs/stable-contract.md` §3). A caller
 * loads this module in a class loader of its own (§8). It calls [renderDump], [analyzeCoverage] and the getters of
 * [Coverage] by reflection, each by its name.
 *
 * Deliberate: the parameters of the entry points are JDK types, and not classes of this module such as
 * [ConsumerInput]. A caller reads their results through JDK types too. See §3.
 *
 * Deliberate: the entry points carry no `@StableContract`, although callers in other builds use them. See §3.
 */
object StableContractFiles {

    /** The result of [analyzeCoverage]: the report, and the failure message, null when the check passes. */
    data class Coverage(val report: String, val failureMessage: String?)

    /**
     * The text of the dump of [sections], each the name of a section and its class directories or jars; see
     * [StableContractDump.render].
     *
     * Deliberate: [sections] is a list of entries, and not a `Map`. The dump writes the sections in the order of the
     * list, which a `Map` does not always keep.
     *
     * @throws IllegalStateException when a class of [sections] has Kotlin metadata that cannot be read.
     * @throws java.io.IOException when a class file or a jar of [sections] cannot be read.
     */
    @JvmStatic
    fun renderDump(sections: List<Map.Entry<String, List<File>>>): String =
        StableContractDump.render(sections.map { it.key to it.value })

    /**
     * The report and the failure message of the coverage check of [consumers] against [providers], with [closingLine]
     * as the last line of the failure message. Each map of [consumers] is a source set of a consumer, and each map of
     * [providers] is a module, with the keys and the values of `docs/specs/stable-contract.md` §3.2.
     *
     * Deliberate: the caller gives [closingLine], and the tool has no closing line of its own. The steps after a change
     * of the annotations depend on the build that runs the check (§8).
     *
     * @throws IllegalArgumentException when a map has no value of the type of §3.2 at one of its keys.
     * @throws IllegalStateException when a class of [consumers] or [providers] has Kotlin metadata that cannot be read.
     * @throws java.io.IOException when a file of [consumers] or [providers] cannot be read.
     */
    @JvmStatic
    fun analyzeCoverage(consumers: List<Map<String, *>>, providers: List<Map<String, *>>, closingLine: String): Coverage {
        val consumerInputs = consumers.map { entry ->
            ConsumerInput(
                entry.string(CONSUMER, "name"),
                entry.string(CONSUMER, "sourceSet"),
                entry.files(CONSUMER, "classes"),
                entry.files(CONSUMER, "sources"),
            )
        }
        val providerInputs = providers.map { entry ->
            ProviderInput(entry.string(PROVIDER, "module"), entry.boolean(PROVIDER, "published"), entry.files(PROVIDER, "jars"))
        }
        val result = StableContractCoverage.analyze(consumerInputs, providerInputs)
        return Coverage(result.report(), result.failureMessage(closingLine))
    }

    private const val CONSUMER = "consumer"
    private const val PROVIDER = "provider"

    private fun Map<String, *>.string(role: String, key: String): String =
        get(key) as? String ?: throw invalid(role, key, "String")

    private fun Map<String, *>.boolean(role: String, key: String): Boolean =
        get(key) as? Boolean ?: throw invalid(role, key, "Boolean")

    private fun Map<String, *>.files(role: String, key: String): List<File> {
        val list = get(key) as? List<*> ?: throw invalid(role, key, "List of File")
        return list.map { it as? File ?: throw invalid(role, key, "List of File") }
    }

    private fun Map<String, *>.invalid(role: String, key: String, type: String) =
        IllegalArgumentException("The $role entry $this has no $type at the key \"$key\".")
}
