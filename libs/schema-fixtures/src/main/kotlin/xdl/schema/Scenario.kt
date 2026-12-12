package xdl.schema

/**
 * A golden scenario of the schema parser: a schema source and what its parse must give. [ScenarioLoader] reads it
 * from a YAML file.
 */
data class Scenario(
    /** The name of the YAML file of the scenario, such as `closed.yaml`. */
    val file: String,
    val name: String,
    val schema: String,
    val expected: Expectation,
) {
    /** What the parse of a scenario's [schema][Scenario.schema] must give: an [Ast] or [Errors]. */
    sealed interface Expectation

    /** The `ast:` of a valid scenario, the expected text form of the AST of its source. */
    data class Ast(val dump: String) : Expectation

    /** The `errors:` of an invalid scenario, the expected text form of its parse errors. */
    data class Errors(val text: String) : Expectation
}
