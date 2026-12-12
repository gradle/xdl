package xdl.schema

import io.kotest.core.spec.style.FunSpec

/**
 * A helper for whoever writes a scenario of
 * `libs/schema-fixtures/src/main/resources/schema-scenarios/refinements.yaml`, and not a check. It prints the
 * [Dumper] text of each refinement source that it lists, for the `ast:` of the scenario, and checks only that each
 * source parses. It runs only with `-Dxdl.snapshot=true`, which `libs/schema/build.gradle.kts` passes on to the test
 * JVM.
 */
class SnapshotRefinements : FunSpec({
    val enabled = System.getProperty("xdl.snapshot")?.toBooleanStrictOrNull() == true

    val cases = listOf(
        "positive Int via comparison" to "type Positive = Int where it > 0\n",
        "not-zero Int via inequality" to "type NonZero = Int where it != 0\n",
        "equality on Symbol" to "type AlwaysOn = Symbol where it == :on\n",
        "comparison with Float literal" to "type Probability = Float where it >= 0.0\n",
        "int range membership" to "type Port = Int where it in 1..65535\n",
        "range bounds preserved as literals" to "type X = Int where it in 5..1\n",
        "set membership over symbols" to "type Mode = Symbol where it in [:on, :off, :auto]\n",
        "set membership over strings" to "type Tier = String where it in [\"bronze\", \"silver\", \"gold\"]\n",
        "single-element set" to "type One = Int where it in [1]\n",
        "trailing comma in set membership" to "type Mode = Symbol where it in [:on, :off,]\n",
        "regex via raw string" to "type PackageName = String where it matches r\"[a-z][a-z0-9-]*\"\n",
        "regex via regular string with escapes" to "type Digits = String where it matches \"\\\\d+\"\n",
        "regex with anchors" to "type Anchored = String where it matches r\"^[a-z]+$\"\n",
        "length comparison" to "type ShortName = String where length <= 32\n",
        "length range membership" to "type Token = String where length in 1..64\n",
        "length equality" to "type Eight = String where length == 8\n",
    )

    test("snapshot refinement scenarios").config(enabled = enabled) {
        for ((name, schema) in cases) {
            val result = Parser.parse("scenario", schema)
            check(result is ParseResult.Valid) { "Parse failed for '$name': $result" }
            val dump = Dumper.dump(result.file, result.sourceMap)
            println("=== $name ===")
            println("schema:")
            schema.lines().filter { it.isNotEmpty() }.forEach { println("  $it") }
            println("ast:")
            dump.lines().filter { it.isNotEmpty() }.forEach { println("  $it") }
            println()
        }
    }
})
