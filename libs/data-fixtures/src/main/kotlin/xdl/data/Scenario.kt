package xdl.data

/**
 * A golden scenario of the parser of the configuration language: a configuration source and what its parse must give.
 * [ScenarioLoader] reads it from a YAML file.
 */
data class Scenario(
    /** The name of the YAML file of the scenario, such as `map-values.yaml`. */
    val file: String,
    val name: String,
    val source: String,
    val expected: Expectation,
) {
    /** What the parse of a scenario's [source][Scenario.source] must give: an [Ast] or [Errors]. */
    sealed interface Expectation

    /** The `ast:` of a valid scenario, the text that [Dumper] must give for the AST of its source. */
    data class Ast(val dump: String) : Expectation

    /** The `errors:` of an invalid scenario, the expected text form of its parse errors. */
    data class Errors(val text: String) : Expectation
}
