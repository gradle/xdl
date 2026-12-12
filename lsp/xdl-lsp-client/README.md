# xdl-lsp-client

The module builds the `xdl-lsp-client` program, which validates `.xdls` and `.xdl` files with the
language server and prints the server's JSON exports. Agents run it through the skills, and
developers from the command line. The program is an LSP client of a warm
[`xdl-lsp`](../xdl-lsp/README.md) server, which it reaches over the Unix socket of the workspace.

Production dependency: LSP4J, and no xdl module but the compile-only `:xdl-annotations` of the
`xdl.published-library` convention; the reason is the `Deliberate:` in `build.gradle.kts`.

## Usage

```
usage:
  xdl-lsp-client validate     [--root <dir>] <file>...
  xdl-lsp-client effective    [--root <dir>] <file>
  xdl-lsp-client explain      [--root <dir>] <file>
  xdl-lsp-client catalog      [--root <dir>] <file>
  xdl-lsp-client list-scripts  --root <dir>
  xdl-lsp-client model        [--root <dir>] [--dump] [--node <id>] <file>
  xdl-lsp-client edit         [--root <dir>] [--dry-run] <file> [<textSha>] <ops-json | ->
  xdl-lsp-client undo         [--root <dir>] <file> <resultSha>
```

The program prints this text on standard error when the command line is not one of these forms.
The options may come before the verb or after it. Every other argument is a file, except the ops and
the hashes of `edit` and `undo`. A file whose
name ends in `.xdls` is read as a schema, and any other file as a configuration.

- `validate` asks the server for the diagnostics of each file and prints them as one JSON array, one
  diagnostic per line. It prints `[]` when there is none. A diagnostic has the absolute path of the
  `file`, its `severity` (`error`, `warning`, `info` or `hint`), a `range` of 1-based `line`, `col`,
  `endLine` and `endCol`, the `message`, and the `source` and `code` when the server gives them. The
  array has no format marker.
- `effective` prints the effective definition of a configuration file: each property's value, type
  and provenance. A configuration with errors prints a partial tree, without the properties that
  failed; `validate` reports the errors.
- `explain` prints the defaults contributions of each property of a configuration file, in the
  order they are folded.
- `catalog` prints the schema catalog a schema or configuration file resolves against: its roots,
  extensions, traits, records, unions and refinements.
- `list-scripts` prints the `.gradle.xdl` scripts of the build whose settings script is
  `settings.gradle.xdl` in `--root`, as paths relative to it, the settings script first. It reads
  them from the manifest `xdl-gradle-sync` writes, and the list is empty when there is none.
- `model` prints the model that the edit planner reads of a configuration file, as an export. With
  `--dump`, it prints the model's text form instead, headed by `textSha <hash>`, from which an agent
  reads the ids and the values of the nodes. `--node <id>` limits either to the subtree of that node.
- `edit` plans the ops against the configuration file on the server, then writes the result unless
  `--dry-run` is given. The ops are one JSON op or a JSON array of ops, and `-` reads them from
  standard input. A `textSha`, before or after the ops, is the hash of the text that they were
  written against, as `model --dump` gives it. The file is written only while it still has the text
  that the server planned against, and its old text is kept for `undo` when it can be saved. The
  program prints the server's answer and, once the file is written, without its `edits` and its
  `textSha`. When the change removed a value the file held (`lost`), the program also says so on
  standard error, with the `undo` command that puts the file back.
- `undo` puts the file back as it was before the `edit` that wrote `<resultSha>`, and prints the hash
  of the restored text. It does so only while the file is still that edit's result, and needs no
  server.

The answers of `model`, `edit` and `undo`, and the flow of an agent around them, are specified in
[`docs/specs/edit-planner-for-agents.md`](../../docs/specs/edit-planner-for-agents.md) §4.3 and
§5, and the ops in [`docs/specs/visual-editor-edits.md`](../../docs/specs/visual-editor-edits.md)
§1.

For example, `xdl-lsp-client model --dump app.xdl` prints the nodes of `app.xdl`, one line each
with its name, type, state and value. The following sets its `version` to `21`, then puts the file
back with the `resultSha` of the answer:

```
xdl-lsp-client edit app.xdl '{"op": "set", "node": "version", "literal": "21"}'
xdl-lsp-client undo app.xdl <resultSha>
```

Each export is a JSON object that leads with `"format": N`. Its shape is documented in
`agents/skills/xdl-lang/skills/xdl-authoring/reference/effective-values.md`.

`--root <dir>` names the workspace: the server scans its `.xdls` files and reads the manifest
`xdl-gradle-sync` writes in it, and a configuration file resolves against them. The socket is
derived from `--root` as written, so give an absolute path: `.` and its absolute form reach two
servers.
Without `--root`, the workspace is the top level of the git work tree of the current directory, else
`$CLAUDE_PROJECT_DIR` when it is set, else the current directory. An empty `$CLAUDE_PROJECT_DIR`
makes the workspace `/`. `GIT_DIR` and `GIT_WORK_TREE` change the work tree as they do for git.

## Output and exit codes

Standard output carries answers and nothing else: the diagnostics array, an export, the text of
`model --dump`, or the answer of `edit` or `undo`. Anything on standard output is an answer. Every
failure leaves standard output empty. A usage error prints the
usage text on standard error. Any other failure prints one line there, `xdl-lsp-client: <summary>`,
and sometimes the detail after it, its first line indented.

| Exit | Meaning |
|---|---|
| `0` | `validate` found no diagnostic, or an export, a model dump, an edit's answer or a restore was printed |
| `1` | `validate` printed at least one diagnostic; no other verb exits with `1` |
| `2` | nothing was validated, exported, edited or restored |
| `3` | the server refused the edit as asked; the reason is on standard error |
| `4` | the file is not the text that the request was about, so nothing was written or restored, or the server stayed busy for `edit` or `model` |

The summaries of an exit with `2`:

- `cannot read file`: a path on the command line cannot be read. Every file is read before the
  server is contacted, so nothing is validated or exported.
- `xdl-lsp server not available`: no server listens on the socket, and none could be started within
  a minute. The detail says why, such as no `xdl-lsp` beside the program or on `PATH`.
- `xdl-lsp export format mismatch`: the server answers in another format than this program reads,
  because the two come from different builds. The detail says which is older. The export is not
  printed.
- `xdl-lsp returned no result`: the server does not implement the verb's command, because it
  is older than this program.
- `xdl-lsp has no edit planner`: for `model` and `edit`, the server does not announce the edit
  planner at `initialize`, and the program sends it no command. Edit the text by hand, or reach a
  server with the planner as below.
- `xdl-lsp edit planner version mismatch`: for `model` and `edit`, the server announces an edit
  planner of another version than this program reads. The detail says which is older, or, for an
  announced value that is not an integer version, such as `1.5`, names that value.
- the server's own message, with no detail, for a request it refused, but an edit that it refuses as
  asked, which exits with `3`. `effective` and `explain` give
  `no effective definition for this document` for a schema, or for a configuration that does not
  parse or names no root. Any verb but `undo` can give `the server is still applying earlier changes; retry
  the request` when the server stays busy for 30 seconds, and `edit` and `model` then exit with `4`.
- `xdl-lsp request failed` for any other failure of the exchange, such as a request unanswered
  within a minute.
- for `edit`, `usage`, with the usage text as its detail, for arguments after the file that are not
  one ops argument and at most one `textSha`, and `the planned edits do not give the planned text`;
  for `undo`, `no edit wrote this text; nothing to restore`.

The four summaries from `xdl-lsp export format mismatch` to `xdl-lsp edit planner version mismatch`
come from a server of another build than this program. Their detail ends with the socket, the name
and the version that the server gives in its answer to `initialize`, and what to do: stop that
server with the command that the detail gives, `kill`, or PowerShell's `Stop-Process` on Windows,
or run the `xdl-lsp-client` of the server's installation. After the stop, the next run starts the `xdl-lsp` beside the program, or the one on
`PATH` when the program has none beside it, which then has to be of the program's build (see "The
server"). For example, the program of a Gradle distribution that reached a server that the skills'
hook started from `PATH` prints:

```
xdl-lsp-client: xdl-lsp edit planner version mismatch
  the xdl-lsp server is newer than this client (it serves editPlanner version 2); this client reads version 1 — the server on /run/user/1000/xdl-lsp-0123456789abcdef.sock is xdl-lsp 0.2.0; stop it with kill $(cat /run/user/1000/xdl-lsp-0123456789abcdef.pid), and this client starts /opt/gradle/tools/bin/xdl-lsp at its next run, or run the xdl-lsp-client of that server's installation
```

The summaries of an exit with `4`:

- `the document changed since its editor model was built`: for `edit`, the file is not the text
  that the `textSha` was taken of, or it changed while the server planned the edit. Nothing is
  written.
- `the file changed after that edit; nothing restored`: for `undo`, the file is no longer the text
  that the edit wrote.
- `the server is still applying earlier changes; retry the request`, for `edit` and `model`, when
  the server stays busy for 30 seconds. The file did not change.

A command line that is not a usage form prints the usage text and exits with `2`.

## The server

The program talks to the `xdl-lsp` server of the workspace over a Unix socket,
`xdl-lsp-<hash>.sock`, where `<hash>` is the first 16 hex digits of the SHA-256 of the workspace
path. On Windows, the path is spelled with `/` and an upper-case drive letter, as in
`C:/work/repo`. The socket is in `$XDG_RUNTIME_DIR` when it is set and not blank, else in
`$HOME/.cache/xdl`. When no server listens, the program starts an `xdl-lsp` in socket mode and
records the pid of the server's JVM in `xdl-lsp-<hash>.pid` beside the socket. That server's output is discarded. It inherits the
program's environment, so `XDL_LSP_LOG_FILE` set for the run gives it a log file.

The program starts the `xdl-lsp` of its own installation when it has one: the `xdl-lsp` launcher
in the `bin` directory beside the `lib` directory that holds the program's jar. The `tools`
directory of a Gradle distribution is such an installation, so `<tools>/bin/xdl-lsp-client`, with
`<tools>` the path that `gradle --print-tools-path` prints, starts `<tools>/bin/xdl-lsp` and
needs no `xdl-lsp` on `PATH`. Otherwise, as from the install image of this module, the program starts
the `xdl-lsp` on `PATH`. On Windows, the program starts the batch file `xdl-lsp.bat` of either.

The server stays up until its process is stopped, and the next run reuses it with no new start. It
serves one run at a time, and a concurrent run waits. It keeps running the build it was started
from, so after a reinstall, stop it: kill the process the pid file names. The `SessionStart` hook of
the skills starts the `xdl-lsp` on `PATH` the same way, and their `SessionEnd` hook stops the
process the pid file names.

The socket is derived from the workspace path alone, so the program can reach a server of another
installation or another build, such as the one that the hook started from `PATH`. Only a format, a
planner or a command that the two do not share makes a run fail; `validate`, and an export in the
format of this program, print that server's answers and say nothing of the other build.

## Install

`./gradlew :xdl-lsp-client:installDist` builds the install image, whose launcher is
`lsp/xdl-lsp-client/build/install/xdl-lsp-client/bin/xdl-lsp-client`. The image holds no
`xdl-lsp`, so the program starts the one on `PATH`, and the server's
`lsp/xdl-lsp/build/install/xdl-lsp/bin`, built by `./gradlew :xdl-lsp:installDist`, goes on
`PATH` too. Install the two from one build: a server of another build fails an export with `xdl-lsp
export format mismatch` only when its format differs (see "The server").
`agents/skills/xdl-lang/README.md` gives the commands.

Both launchers run on Java 17 or later, taken from `JAVA_HOME`, else from `PATH`. Without one, a
launcher prints an error and exits with `1`, with nothing on standard output.

## Role in the build

The program shares a contract with the server, `:xdl-lsp`, and with the skills under
`agents/skills/`, which run it to validate a file after an edit, to make a structured edit and to
read effective values. The server answers its export and planner commands and refuses through its
failure channel. The skills' checklists
for a failed run read its failure line, and their hooks derive the socket and pid paths as the
program does. Each contract is in the table below. Other modules run its install image in their
tests.

A Gradle distribution with XDL support has this launcher in its `tools/bin`, beside the `xdl-lsp`
that is started by it. The build of this repository publishes
the program's jar as `org.gradle.xdl:xdl-lsp-client`, with no launcher. `agents/skills/xdl-lang/README.md` gives the commands that build the program and `xdl-lsp` and put
both on `PATH`.

## Where the facts are, for maintainers

The design facts of the program are in the comments of `src/main/kotlin/xdl/lsp/client/`, each at
the declaration that makes it true. The usage above is the command-line contract;
`ReadmeUsageSpec` asserts that its usage block is the program's `USAGE` text.

| Fact | Home |
|---|---|
| Why the exit codes and the output channels are shaped as they are | `main` in `Main.kt` |
| The connection that leaves the server warm for the next run | `main` |
| What makes a command line a usage error | `Args.parse` |
| The server command of each export verb, a string contract with `ExplainCommands` | `EXECUTE_COMMANDS` in `Main.kt` |
| The server commands of the structured-edit verbs and the `data` of a refusal, mirrored from `PlannerCommands` and `ExtensionFailure.REFUSED` | `EDITOR_MODEL`, `EDITOR_MODEL_DUMP`, `PLAN_EDITS` and `REFUSED` in `Main.kt` |
| The gate of `model` and `edit` on the edit planner that the server announces, and the name, the version and the keys that it mirrors from the server | `failOnPlannerSkew`, and `EDIT_PLANNER`, `EDIT_PLANNER_VERSION`, `ANNOUNCEMENT_KEY` and `FEATURES_KEY` in `Main.kt`; `docs/specs/language-server.md` §7 |
| The structured-edit verbs: the request of `edit`, the checks before it writes, the loss note, the saved text of `undo`, and the two forms of `model` | the region "Structured-edit verbs" of `Validator`: `editRequest`, `edit`, `undo` and `model` |
| The exit code of a failure, and the `TODO` on a busy server | `Validator.exitFor` |
| The reading of every input file before a server is contacted, why an unreadable path is a failure and not a diagnostic, and why a failed exchange exits with 2 and not 1 | `Validator.run` |
| The format gate, why a payload of another format is withheld, and why `InitializeResult.serverInfo` is not a second gate | `emitExport`; the parallel is `docs/specs/multiverse-manifest.md` §6 |
| The failure line on standard error, and the summaries the skills' checklists read | `fail` |
| The wording of a failure: a refusal of the server, a missing result, the direction of a skew, and why `ResponseError.data` is not printed | `reasonFor`, `executeCommand` and `skewDetail` |
| What the detail of a skew says to do, from the server that answered and the `xdl-lsp` that the program starts | `skewFix` in `Main.kt` |
| The open and close of a document around a request, why an export pulls no diagnostics first, and the JSON object of a diagnostic | `withOpenDocument`, `exportOne` and `toJson` |
| The start of a server when none listens, and the pid file it records | `connectOrBoot`, with a `TODO` on the pid record |
| Which `xdl-lsp` a start runs: the launcher in the `bin` beside the program's `lib`, else the one on `PATH` | `ServerExecutable` |
| The export format the program reads, mirrored from the server, and the spec that fails when the two differ | `Json.EXPORT_FORMAT` |
| Why the JSON writer is not `:xdl-json`, its one object per line for `grep`, and the limit on its growth | `Json` |
| The format marker an export payload leads with, and the shapes that read as none | `Json.formatOf` |
| The socket-path contract with the hooks' `lib-socket-path.sh`, its four parts, and what a mismatch does | `SocketPath` |
| Why the socket directory is not `$TMPDIR`, who writes and reads the pid file, the hardening of `git` and why `GIT_*` is kept | `SocketPath.socketDir`, `SocketPath.pidFileForKey` and `SocketPath.gitCommand` |
| The stream adapters over the socket, why the `Channels` streams are not used, and the twin in `:xdl-lsp` | `ChannelStreams` |
| The client side of the connection, which ignores the server's notifications | `NoopClient` |
| Why the module depends on no xdl module | `build.gradle.kts` |
| The inputs of the test task (the two install images, the twin sources, the hooks) | `build.gradle.kts` |

## Test

`./gradlew :xdl-lsp-client:test` runs the ten test classes in `src/test/kotlin/xdl/lsp/client/`:
`ArgsAndJsonSpec`, `ChannelStreamsTwinSpec`, `ReadmeUsageSpec`, `SocketPathSpec`,
`WindowsQuotedSpec`, `ServerExecutableSpec`, `ExportFormatGateSpec`, `RoundTripSpec`,
`StructuredEditSpec` and `HooksSpec`. What each checks is in its doc comment. The last four run the installed program
through `runClientBinary` in `ClientBinary.kt`, and the test task builds the install images first;
see `build.gradle.kts`. A case skips when something it runs is missing: an install image, bash, the
hooks, or both hashing tools the hooks accept (`shasum` and `sha256sum`).
