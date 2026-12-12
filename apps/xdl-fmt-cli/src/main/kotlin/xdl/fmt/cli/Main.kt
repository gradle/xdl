package xdl.fmt.cli

import xdl.format.Formatter
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

private const val EXIT_SUCCESS = 0
private const val EXIT_WOULD_CHANGE = 1
private const val EXIT_ERROR = 2

/**
 * Runs the `xdl-fmt` program, whose command line is [USAGE].
 *
 * These facts of the contract are not in [USAGE]:
 *
 * - The program reads standard input and the files as UTF-8, and writes the files as UTF-8.
 * - With file arguments and neither `-w` nor `--check`, it prints the canonical form of each file on standard output.
 *   The files come in the order given, with nothing between them.
 * - `-w` writes only a file that would change. `--check` on standard input that parses prints nothing.
 * - A message goes to standard error as one line, `xdl-fmt: <message>`. After the message of a usage error, the
 *   program prints [USAGE] there.
 * - With several files, the program goes on after a file that fails, and exits with the highest code among them. A
 *   file whose name ends in neither `.xdls` nor `.xdl` is a failure, with [EXIT_ERROR].
 * - For a source that does not parse, the message is the first parse error as `<name>:<line>:<column>: <error>`,
 *   where `<name>` is the path or `<stdin>`. The program prints nothing else for the source and does not write its
 *   file (`docs/specs/canonical-format.md` §1.1).
 *
 * The command line follows gofmt's, and takes `--check` from rustfmt.
 *
 * [EXIT_WOULD_CHANGE] is a finding about the input, and [EXIT_ERROR] is a failure of the run. The program keeps the
 * two codes apart so that a `--check` step in CI shows whether the run failed. When an exception escapes [main], the
 * JVM exits with 1, the value of [EXIT_WOULD_CHANGE], although the run failed; see the `TODO` of [parseArgs].
 *
 * Deliberate: a source that does not parse exits with [EXIT_ERROR], not [EXIT_WOULD_CHANGE], since `-w` cannot format
 * it. gofmt also exits with 2 on a parse error.
 *
 * TODO: Read standard input only after [run] parses the arguments, and only to format it. Today [main] reads standard
 * input to its end before [run] parses the arguments, in every mode. In a terminal, `xdl-fmt --help` and
 * `xdl-fmt --check foo.xdl` wait for Ctrl-D, and a run whose standard input stays open waits for it to close.
 *
 * TODO: Stop losing characters on standard output. Today the program reads standard input and the files, and writes
 * the files, in UTF-8. `System.out` writes in the locale's charset, and writes `?` for a character that the charset
 * cannot encode. Under the `C` locale, `xdl-fmt` prints `café` as `caf?`, and an editor that replaces its buffer with
 * the output loses the `é`.
 *
 * TODO: Report standard input that is not valid UTF-8, as the program reports a file that is not valid UTF-8. Today
 * [main] decodes it with `decodeToString`, which replaces each malformed byte sequence with U+FFFD, and the run goes
 * on as for valid input. A filter over a buffer in another charset then loses characters.
 */
fun main(args: Array<String>) {
    exitProcess(run(args, System.`in`.readBytes().decodeToString(), System.out, System.err))
}

/**
 * The exit code of the program on [args], with [stdin] as the text of its standard input. Writes its output to
 * [stdout] and [stderr], and under `--write` rewrites each file that would change.
 *
 * It takes its standard input and its output streams as parameters, and is `internal`, so that a test runs the
 * program in-process.
 */
internal fun run(
    args: Array<String>,
    stdin: String,
    stdout: Appendable,
    stderr: Appendable,
): Int {
    val parsed = try {
        parseArgs(args)
    } catch (e: UsageError) {
        stderr.append("xdl-fmt: ${e.message}\n")
        stderr.append(USAGE)
        return EXIT_ERROR
    }
    return when (parsed) {
        is Mode.Help -> {
            stdout.append(USAGE)
            EXIT_SUCCESS
        }
        is Mode.Stdin -> when (val outcome = Formatter.formatOrFailure(stdin, parsed.language)) {
            is Formatter.Outcome.Unparsable -> {
                stderr.append(parseErrorMessage(STDIN_NAME, outcome))
                EXIT_ERROR
            }
            is Formatter.Outcome.Formatted -> if (parsed.check) {
                if (outcome.text == stdin) EXIT_SUCCESS else EXIT_WOULD_CHANGE
            } else {
                stdout.append(outcome.text)
                EXIT_SUCCESS
            }
        }
        is Mode.Files -> processFiles(parsed, stdout, stderr)
    }
}

/**
 * The exit code of the worst outcome among the files of [mode]. Formats the files as the flags of [mode] select, and
 * goes on after a file that fails.
 */
private fun processFiles(mode: Mode.Files, stdout: Appendable, stderr: Appendable): Int {
    // The exit codes rise with severity, which the `maxOf` calls below depend on.
    var exit = EXIT_SUCCESS
    for (path in mode.paths) {
        val language = languageForPath(path) ?: run {
            stderr.append("xdl-fmt: cannot infer language for $path (expected .xdls or .xdl)\n")
            exit = maxOf(exit, EXIT_ERROR)
            continue
        }
        val source = try {
            Files.readString(path)
        } catch (e: Exception) {
            stderr.append("xdl-fmt: cannot read $path: ${e.message}\n")
            exit = maxOf(exit, EXIT_ERROR)
            continue
        }
        val formatted = when (val outcome = Formatter.formatOrFailure(source, language)) {
            is Formatter.Outcome.Unparsable -> {
                stderr.append(parseErrorMessage(path.toString(), outcome))
                exit = maxOf(exit, EXIT_ERROR)
                continue
            }
            is Formatter.Outcome.Formatted -> outcome.text
        }
        when {
            mode.check -> {
                if (formatted != source) {
                    stderr.append("$path\n")
                    exit = maxOf(exit, EXIT_WOULD_CHANGE)
                }
            }
            mode.write -> {
                if (formatted != source) {
                    try {
                        Files.writeString(path, formatted)
                    } catch (e: Exception) {
                        stderr.append("xdl-fmt: cannot write $path: ${e.message}\n")
                        exit = maxOf(exit, EXIT_ERROR)
                    }
                }
            }
            else -> stdout.append(formatted)
        }
    }
    return exit
}

private const val STDIN_NAME = "<stdin>"

private fun parseErrorMessage(name: String, failure: Formatter.Outcome.Unparsable): String {
    // Each message is one line (see `main`), and a parser message can quote a raw string that spans lines.
    val message = failure.message.replace("\r", "\\r").replace("\n", "\\n")
    return "xdl-fmt: $name:${failure.line}:${failure.column}: $message\n"
}

private fun languageForPath(path: Path): Formatter.Language? = when {
    path.toString().endsWith(".xdls") -> Formatter.Language.Xdls
    path.toString().endsWith(".xdl") -> Formatter.Language.Xdl
    else -> null
}

/**
 * The mode of a run, which [parseArgs] reads from the command line. It is [Help] when [parseArgs] reads `-h` or
 * `--help`, and otherwise [Stdin] or [Files], by whether the command line has a file argument.
 */
private sealed interface Mode {
    data object Help : Mode
    data class Stdin(val language: Formatter.Language, val check: Boolean) : Mode
    /**
     * The mode in which [run] takes the language of a path from its extension. [write] and [check] are not both true,
     * since [parseArgs] rejects the pair.
     */
    data class Files(val paths: List<Path>, val write: Boolean, val check: Boolean) : Mode
}

/**
 * The failure of [parseArgs] for a command line that is not valid, with the reason as its message. [run] prints the
 * message and [USAGE] on standard error.
 */
private class UsageError(message: String) : RuntimeException(message)

/**
 * The mode of the command line [args].
 *
 * TODO: For a file argument that the locale's charset cannot encode, print a message and exit with [EXIT_ERROR].
 * Today `Path.of` throws an `InvalidPathException` for it, for example for a non-ASCII name under the `C` locale. The
 * exception escapes [run] and [main]. The JVM prints a stack trace and exits with 1, the code of a `--check` finding.
 * CI then reports a canonical file as needing formatting.
 *
 * @throws UsageError when [args] are not a valid command line, with the reason as its message.
 */
private fun parseArgs(args: Array<String>): Mode {
    var write = false
    var check = false
    var explicitLang: Formatter.Language? = null
    val files = mutableListOf<Path>()
    var i = 0
    while (i < args.size) {
        when (val a = args[i]) {
            "-h", "--help" -> return Mode.Help
            "-w", "--write" -> { write = true; i++ }
            "--check" -> { check = true; i++ }
            "--lang" -> {
                if (i + 1 >= args.size) throw UsageError("--lang requires an argument (xdls|xdl)")
                explicitLang = when (val v = args[i + 1]) {
                    "xdls" -> Formatter.Language.Xdls
                    "xdl" -> Formatter.Language.Xdl
                    else -> throw UsageError("--lang must be 'xdls' or 'xdl' (got '$v')")
                }
                i += 2
            }
            "--" -> {
                i++
                while (i < args.size) { files.add(Path.of(args[i])); i++ }
            }
            else -> {
                if (a.startsWith("-")) throw UsageError("unknown option: $a")
                files.add(Path.of(a))
                i++
            }
        }
    }
    if (write && check) throw UsageError("--write and --check are mutually exclusive")
    return if (files.isEmpty()) {
        val lang = explicitLang ?: throw UsageError("--lang is required when reading from stdin")
        if (write) throw UsageError("--write is not valid with stdin input")
        Mode.Stdin(language = lang, check = check)
    } else {
        if (explicitLang != null) throw UsageError("--lang only applies to stdin input; file language is inferred from extension")
        Mode.Files(paths = files, write = write, check = check)
    }
}

/**
 * The command line, which the program prints on standard output for `-h` or `--help`, and on standard error after
 * the message of a usage error. A test asserts that the user documentation shows it verbatim.
 */
internal const val USAGE = """Usage: xdl-fmt [options] [file ...]

Formats XDL schema (.xdls) and configuration (.xdl) files canonically.
With no file args, reads stdin (requires --lang xdls|xdl) and writes to stdout.

Options:
  --lang xdls|xdl   Language of stdin input.
  -w, --write        Rewrite each file in place.
  --check            Exit non-zero (1) if any file would change. Prints
                     the file paths needing formatting to stderr.
  -h, --help         Show this help and exit.
  --                 Stop option parsing; remaining args are files.

Exit codes:
  0  success / --check clean
  1  --check failed (file would change)
  2  usage / I/O / parse error
"""
