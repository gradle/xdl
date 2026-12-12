# xdl-fmt-cli

The module builds the `xdl-fmt` program, which formats XDL schema (`.xdls`) and configuration
(`.xdl`) files into their canonical form. It reads standard input or files. It prints the result,
rewrites the files in place, or checks in CI that they are formatted. This README is the
program's user documentation.

## Usage

```
Usage: xdl-fmt [options] [file ...]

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
```

The program prints this text on standard output for `-h` or `--help`, and exits with `0`. It
reads no argument after that option. The sections below give the details the text leaves out.

The program has no option for the line width or the indentation. The rules of the canonical
form, and the places where the formatter does not meet them today, are in
[`docs/specs/canonical-format.md`](../../docs/specs/canonical-format.md).

Today the program reads standard input to its end before it reads its arguments, in every mode,
`--help` included. So in a terminal, a run with file arguments or with `--help` waits for Ctrl-D,
and a run in a script whose standard input stays open waits for it to close. There, redirect
standard input from `/dev/null`, as in `xdl-fmt --check foo.xdl < /dev/null`.

### Standard input

With no file argument, the program formats standard input, which it reads as UTF-8. `--lang`
gives its language: `xdls` for a schema, `xdl` for a configuration. `--lang` is required, and
`--write` is a usage error.

- With no option, the program prints the canonical form on standard output.
- With `--check`, it prints nothing, and exits with `1` when the input would change.

Input that does not parse is an error in both modes (see "A document that does not parse").

### Files

With file arguments, the language of a file comes from the end of its name. A name ending in
`.xdls` is a schema, and a name ending in `.xdl` is a configuration. `--lang` is then a usage
error. The program formats the files in the order given.

- With no option, the program prints the canonical form of each file on standard output. The
  files follow one another, with nothing between them.
- With `-w` or `--write`, it rewrites each file that would change, and prints nothing on standard
  output. A file already in canonical form is not written.
- With `--check`, it rewrites nothing and prints nothing on standard output. It prints the path of
  each file that would change on standard error, one per line, and exits with `1`.

`-w` and `--check` together are a usage error. After `--`, every argument is a file, also one
that starts with `-`. Before it, an argument that starts with `-` and is not an option is a usage
error.

The program reads and writes a file as UTF-8, so it cannot read a file that is not valid UTF-8. It
reports on standard error a file whose name ends in neither `.xdls` nor `.xdl`, that cannot be
read or written, or that does not parse. It then goes on with the next file.

### A document that does not parse

The program does not format a document that does not parse, in any mode. It prints nothing on
standard output for the document, `-w` does not rewrite it, and `--check` does not list it as a
file that would change. The program prints the first parse error of the document on standard error
instead, and exits with `2`:

```
$ xdl-fmt --check broken.xdl
xdl-fmt: broken.xdl:2:1: unexpected end of input; expected '}'
```

The message is `xdl-fmt: <name>:<line>:<column>: <error>`. `<name>` is the path of the file, or
`<stdin>` for standard input. The line and the column count from 1, and the
column counts UTF-16 code units, as the language server does. The program writes a line break in
the error as `\n`, and a carriage return as `\r`, so that the message stays on one line.

`-w` cannot format such a document, so `--check` reports it as an error and not as a file that
would change. The language server, `xdl-lsp`, reports the same parse errors in an editor.

## Output and exit codes

Standard output carries only formatted text, or the usage text for `--help`. A message goes to
standard error as one line, `xdl-fmt: <message>`. A usage error prints its message and then the
usage text there. The paths that `--check` lists go to standard error too, with no prefix.

| Exit | Meaning |
|---|---|
| `0` | success, or `--check` found nothing to change |
| `1` | `--check` found that standard input or a file would change |
| `2` | a usage error, a document that does not parse, or a file whose language is unknown, that cannot be read, or that cannot be written |

With several files, the program exits with the highest code among them. So a run in which a file
fails, for example because it does not parse, exits with `2`, also when `--check` found another
file to change. Standard error then holds the message of the failure and the path of the file to
change, in the order of the files. In CI, `1` then means that a file needs formatting, and `2` that
the run failed. A run that stops with a Java stack trace exits with `1` too. So does a launcher
that finds no Java 17 or later (see "Install").

## Examples

```sh
# Print the canonical form of a configuration read from standard input.
$ printf 'javaLib {version 17  }\n' | xdl-fmt --lang xdl
javaLib { version 17 }

# Rewrite the schemas of a directory in place.
$ xdl-fmt -w src/main/xdl/*.xdls

# In CI, fail when a build script is not in canonical form.
$ xdl-fmt --check settings.gradle.xdl build.gradle.xdl
```

To format an editor's buffer, run the program as a filter, as in the first example, with
`--lang xdls` or `--lang xdl`.

## Install

`./gradlew :xdl-fmt-cli:installDist` builds the install image, whose launcher is
`apps/xdl-fmt-cli/build/install/xdl-fmt/bin/xdl-fmt`. Put its `bin` directory on `PATH` to run the
program as `xdl-fmt`. A Gradle distribution with XDL support has the launcher in its `tools/bin`.
This build publishes the program's jar as
`org.gradle.xdl:xdl-fmt-cli`, with no launcher.

The launcher runs on Java 17 or later, taken from `JAVA_HOME`, else from `PATH`. Without one, it
prints an error on standard error and exits with `1`, with nothing on standard output.

## For maintainers

Production dependency: [`:xdl-format`](../../libs/format/README.md), whose formatter the program runs
on each input.

The design facts of the program are in the comments of `src/main/kotlin/xdl/fmt/cli/Main.kt`, each
at the declaration that makes it true. The usage above is the command-line contract.
`ReadmeUsageSpec` asserts that its usage block is the program's `USAGE` text.

| Fact | Home |
|---|---|
| Where the command line comes from, why exit `1` and exit `2` are kept apart, why a document that does not parse exits with `2`, and the exit code of an exception that escapes `main` | `main` in `Main.kt` |
| Why the program runs from a function that takes its input and its output streams | `run` |
| The inputs of the test task, and its dependency on `installDist` | `build.gradle.kts` |

`./gradlew :xdl-fmt-cli:test` runs the two test classes in `src/test/kotlin/xdl/fmt/cli/`,
`MainSpec` and `ReadmeUsageSpec`. What each checks is in its doc comment.
