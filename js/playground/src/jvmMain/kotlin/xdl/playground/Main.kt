package xdl.playground

import java.io.File
import kotlin.system.exitProcess

/**
 * Runs one case of the golden harness, or a batch of cases, through the facade on the JVM. The JS runner,
 * `js/playground/golden/run-js.mjs`, takes the same command line. The harness compares the two outputs of a case byte
 * for byte. The command line is one of these:
 *
 * - `<schema> <config>`: the validation of the two files;
 * - `complete-schema <schema> <needle>`: the completion of the schema at the needle (see [cursorAfter]);
 * - `complete-config <schema> <config> <needle>`: the completion of the configuration at the needle;
 * - `editor-model <schema> <config>`: the model of the visual editor;
 * - `plan-edit <schema> <config> <op-file>`: the plan of the op that `op-file` holds in JSON;
 * - `tokenize-schema`, `tokenize-config`, `semantic-schema`, `semantic-config`, `format-schema` or `format-config`,
 *   with one `<file>`: the surface tokens, the semantic tokens or the canonical form of the file;
 * - `batch <manifest> <outDir>`: every case of the manifest (see [runBatch]).
 *
 * A single case prints its output on stdout. With an argument vector that matches no mode, `main` fails with the usage
 * message, which leaves out some modes today (see the `TODO` in [runCase]). When a single case fails, its exception
 * escapes `main`, and the JVM exits with 1.
 */
fun main(args: Array<String>) {
    if (args.size == 3 && args[0] == "batch") {
        runBatch(File(args[1]), File(args[2]))
        return
    }
    print(runCase(args))
}

private fun runCase(args: Array<String>): String = when {
    args.size == 2 && args[0] == "tokenize-schema" -> tokenizeSchemaToJson(File(args[1]).readText())
    args.size == 2 && args[0] == "tokenize-config" -> tokenizeConfigToJson(File(args[1]).readText())
    args.size == 2 && args[0] == "semantic-schema" -> semanticSchemaToJson(File(args[1]).readText())
    args.size == 2 && args[0] == "semantic-config" -> semanticConfigToJson(File(args[1]).readText())
    args.size == 2 && args[0] == "format-schema" -> formatSchemaText(File(args[1]).readText())
    args.size == 2 && args[0] == "format-config" -> formatConfigText(File(args[1]).readText())
    args.size == 3 && args[0] == "editor-model" -> editorModelToJson(File(args[1]).readText(), File(args[2]).readText())
    args.size == 4 && args[0] == "plan-edit" ->
        planEditToJson(File(args[1]).readText(), File(args[2]).readText(), File(args[3]).readText())
    args.size == 2 -> validateToJson(File(args[0]).readText(), File(args[1]).readText())
    args.size == 3 && args[0] == "complete-schema" -> {
        val schema = File(args[1]).readText()
        completeSchemaToJson(schema, cursorAfter(schema, args[2]))
    }
    args.size == 4 && args[0] == "complete-config" -> {
        val schema = File(args[1]).readText()
        val config = File(args[2]).readText()
        completeConfigToJson(schema, config, cursorAfter(config, args[3]))
    }
    // TODO: List the `semantic-*`, `format-*` and `batch` modes in the usage message. Today it leaves them out.
    else -> error(
        "usage: <schema> <config> | complete-schema <schema> <needle> | " +
            "complete-config <schema> <config> <needle> | tokenize-schema <schema> | tokenize-config <config> | " +
            "editor-model <schema> <config> | plan-edit <schema> <config> <op-file>",
    )
}

/**
 * Runs the cases of [manifest] in this JVM, and writes the output of each to [outDir]. Exits with 1 after the last case
 * when a case failed.
 *
 * The manifest has one line per case, `<kind> <name> <argv…>`, with its fields separated by tabs. A field holds no
 * tab. The argv of a `case` line is the command line of a single case. A `twice` line is a second formatting in JS
 * only, which this function skips.
 *
 * A case writes its output to `out-<name>.jvm.json`, since the outputs of several cases cannot share stdout. A case
 * that fails writes its stack trace to `jvm-err-<name>.txt`, and no output, and the run goes on.
 *
 * Deliberate: a batch runs every case in one JVM, and not one Gradle invocation per case. An invocation cost seconds
 * of round trip to the Gradle daemon (measurement not recorded).
 */
private fun runBatch(manifest: File, outDir: File) {
    var failures = 0
    for (line in manifest.readLines()) {
        if (line.isEmpty()) continue
        val fields = line.split('\t')
        if (fields[0] != "case") continue
        val name = fields[1]
        val out = File(outDir, "out-$name.jvm.json")
        val err = File(outDir, "jvm-err-$name.txt")
        try {
            // The session would carry one case's state into the next (see `resetSession`).
            resetSession()
            val text = runCase(fields.drop(2).toTypedArray())
            out.writeText(text)
            err.delete()
        } catch (e: Throwable) {
            out.delete()
            err.writeText(e.stackTraceToString())
            System.err.println("golden case failed: $name: $e")
            failures++
        }
    }
    if (failures > 0) exitProcess(1)
}

/** The needle that places the cursor at offset 0. */
private const val START_NEEDLE = "\\0"

/**
 * A space, as a needle spells it.
 *
 * Deliberate: a needle spells a space as `\s`, not as a space, so that the shell and Gradle's `--args` read each needle
 * as one argument.
 */
private const val ESCAPED_SPACE = "\\s"

/**
 * The offset after the first occurrence of the needle [escapedNeedle] in [text], or 0 for [START_NEEDLE].
 *
 * Deliberate: a case places its cursor with a needle, not with an offset. The case then reads as text, and an edit
 * elsewhere in its file moves the cursor only when it adds an earlier occurrence of the needle.
 */
private fun cursorAfter(text: String, escapedNeedle: String): Int {
    if (escapedNeedle == START_NEEDLE) return 0
    val needle = escapedNeedle.replace(ESCAPED_SPACE, " ")
    val at = text.indexOf(needle)
    require(at >= 0) { "needle not found: $needle" }
    return at + needle.length
}
