# xdl-lsp

The module builds the `xdl-lsp` program, the language server of the XDL languages: `.xdls` schemas
and `.xdl` configurations. An editor starts it over standard input and output, one process per
editor session. With `--socket <path>`, it runs instead as one warm server behind a Unix domain
socket, which short-lived clients connect to one after another. This README is the program's user
documentation, for an editor integrator and for a user who starts the server. The design is in the
doc comments of the module's declarations and in the specs that "For maintainers" names.

Production dependencies: `:xdl-lsp-core` (`api`), `:xdl-conventions`, `:xdl-schema`, `:xdl-data`, `:xdl-eval`,
`:xdl-defaults`, `:xdl-format`, `:xdl-lsp-manifest`, `:xdl-json` and Eclipse LSP4J, the only third-party one.
What the module takes from each is in the comments of `build.gradle.kts`.

## Usage

```
xdl-lsp [--log-file <path>]
xdl-lsp --socket <path> [--log-file <path>]
```

The program has no help text, and ignores any other argument. The two options may come in any order.
The argument after an option is its value, whatever it looks like.

- With no `--socket`, the server speaks LSP over standard input and output. Standard output carries
  only the protocol.
- `--socket <path>` binds a Unix domain socket at `<path>` and serves its connections (see "The
  socket server"). The parent directories of `<path>` are created. A `--socket` with nothing after
  it is ignored, and the server runs over standard input and output.
- `--log-file <path>` writes the server's log to `<path>` too (see "Logging"). Without the option,
  the environment variable `XDL_LSP_LOG_FILE` names the file. A `--log-file` with no path after it,
  or a blank value, writes no file, and the variable is then not read.

The launcher passes the environment variables `JAVA_OPTS` and `XDL_LSP_OPTS` to the JVM. One JVM
option is read by the server: `-Dxdl.timing.file=<path>` appends a timing trace to `<path>`, in the
format of `docs/specs/visual-editor-ux.md` §12.

## Exit codes

| Exit | When |
|---|---|
| `0` | the stdio server got `exit` after `shutdown` |
| `1` | the stdio server got `exit` with no `shutdown` before it |
| `0` | the stdio server's client process ended: the server polls the `processId` of `initialize` every 2 seconds |
| `0` | the stdio server's standard input ended without `exit`; the process ends within about a minute |
| `1` | the socket server cannot bind its socket; the reason is on standard error, as `xdl-lsp: <reason>` |
| `0` | a live server already listens on the socket path; standard error says `xdl-lsp: already running on <path>; leaving it alone`, and nothing is touched |
| `1` | the launcher finds no Java 17 or later (see "Install") |

The socket server runs until its process gets `SIGTERM`, and then exits with the JVM's status for
the signal, 143.

## What the server serves

The server reads a document by the suffix of its URI: `.xdls` is a schema, and `.xdl` a
configuration. Positions are in UTF-16 code units. The client sends each document's full text on
each change, and the text it sent stands for the document until its `didClose`, whatever is on
disk. The server takes several workspace folders and their changes. A client that sends no
workspace folder, and neither `rootUri` nor `rootPath`, gets one inferred from the first `.xdl` on
disk that it opens while the server knows no schema: the top level of its git work tree, else its
directory. The URI that the server makes of the path of a file is spelled as VS Code's
`URI.file(path).toString()` spells it, `file:///c%3A/work/app.xdl` for `C:\work\app.xdl`: the drive
letter in lower case, and each character but a letter, a digit, `-`, `.`, `_`, `~` and `/`
percent-encoded.

Features, for both languages unless a line says otherwise:

- Diagnostics, pushed with `textDocument/publishDiagnostics`. A schema in a universe has its
  diagnostics published whether it is open or not. A configuration has them while it is open,
  and with the `eagerDiagnostics` option also when a synced build claims it. Their `source` is
  `xdls-parse`, `xdl-parse` or `xdl-eval`, and most evaluation diagnostics carry a code. A
  configuration also gets diagnostics of source `xdl-context`: a registry error of its universe,
  over the whole file, and on a build script a condition of its universe, such as a schema missing
  on disk. The stdio server also answers `textDocument/diagnostic`, and does not advertise it.
- Completion, with `{` as the trigger character. `.` is not one: a qualified name is completed when
  the client asks after the dot. The positions and items are in `lsp/xdl-lsp-core/README.md`. An
  item of a union-typed property carries the command `editor.action.triggerSuggest`, which the
  client runs to offer the value.
- Hover, go to definition, find references and rename with `prepareRename`.
- Type hierarchy, for a schema declaration only.
- Document symbols (the outline), workspace symbols (the declarations of every schema universe),
  and folding ranges.
- Formatting, to the canonical form of `docs/specs/canonical-format.md`. The width is 100 columns,
  or the number in the formatting option `xdl.lineWidth` when the client sends a positive one.
- On-type formatting, which indents a new line at Enter and a `}` or `]` typed on a line of its own.
- Code actions. The quick fixes act on a diagnostic: add an import, replace a name with a
  suggestion, qualify an ambiguous head, choose a union branch, add a missing property, set a value
  that a conflict of defaults leaves open, own a container with `reset`, flip `append` and
  `prepend`, empty a seed with `reset`, remove a redundant default, remove a duplicate import. Two
  refactors: "Add Reaction" on a declaration of a schema, which writes a Java reaction class, and
  "Compose as" on a list or map value of a configuration, which wraps it in an op record.
- Code lenses: one at the top of a generated copy of a schema or a plugin descriptor, which opens
  its source; one at the top of an effective view; and, behind the `provenance` options, those of a
  configuration.
- Semantic tokens (full document only) and inlay hints, each behind its initialization option.
- The commands below, through `workspace/executeCommand`.

The server sends the client `window/logMessage`, `window/showMessage`,
`window/showMessageRequest` (a rename that cannot cover every document asks before it applies),
`window/showDocument`, `workspace/applyEdit`, `client/registerCapability` for its file watchers,
and the refresh requests of inlay hints and semantic tokens.

A request is answered against every change the client sent before it. When the server has not
applied those changes within 30 seconds, the request fails with `ContentModified` and the message
`the server is still applying earlier changes; retry the request`. A request that arrives while
the server stops fails with `InvalidRequest`. Formatting, on-type formatting, folding, and the
outline and semantic tokens of a configuration never wait: they read only the text. The order of the
requests and their waits are `docs/specs/language-server.md` §3.

## Commands

Each command takes a JSON array of primitives as its arguments.

| Command | Arguments | Result |
|---|---|---|
| `xdl.refreshSchemas` | none | loads the manifests of the workspace folders again; `null` |
| `xdl.explainValue` | `[uri, line, character]` | the text that explains the value at the position and the defaults it reads |
| `xdl.showEffectiveDefinition` | `[uri]` | the effective view of the configuration, a `.xdl` text (`docs/specs/effective-view.md`) |
| `xdl.effectiveJson` | `[uri]` | the effective definition of the configuration as JSON |
| `xdl.contributionsJson` | `[uri]` | the defaults contributions of each property of the configuration as JSON |
| `xdl.catalogJson` | `[uri]` | the declarations of the universe of the document as JSON |
| `xdl.listScriptsJson` | `[rootPath]` | the `.gradle.xdl` scripts of the build at `rootPath` as JSON |
| `xdl.gotoLocation` | `[uri, startLine, startChar, endLine, endChar]` | sends `window/showDocument` for that range; `null` |
| `xdl.bindReaction` | `[javaUri, todoLine, classRef, descriptorUri…]` | asks which plugin to bind a reaction that "Add Reaction" wrote to, adds it to that descriptor's reactions, and opens the Java file; `null` |

`xdl.gotoLocation` and `xdl.bindReaction` are carried by what the server sends. The parts of an
inlay hint, the lenses that open a file and "Add Reaction" navigate through the first, and "Add
Reaction" runs the second when its edit cannot bind the reaction. A chip of an effective view
carries `editor.action.showReferences`, which the client runs, with the arguments
`[uri, position, locations]`.

`xdl.explainValue` gives `nothing to explain here — no property found at this position.` when no
property is there, and `xdl.showEffectiveDefinition` gives that text when the configuration has no
current evaluation. Each also writes its text under `.gradle/xdl/lsp/` of the document's build, or
else of its workspace folder: an explanation to `explain/<file name>.<property>.txt`, a view and its
sidecar to `effective/`. The client is then asked to open the text. A client that applies a
`CreateFile` writes the view itself.

The four JSON commands return their payload as a string of JSON text. Each payload is an object
that leads with `"format": N`, the version of the shapes. It changes only when a reading of a
payload breaks, and not for an added field, which a reader skips
(`docs/specs/language-server.md` §6.2). The shapes are in the doc
comments of `EffectiveDefinitionJson`, `ContributionsJson` and `CatalogJson`, in
`src/main/kotlin/xdl/lsp/json/`. `xdl.listScriptsJson` gives `{"format": N, "scripts": [...]}`, the
paths relative to the root, the settings script first, from the root build's manifest; `scripts` is
empty when no manifest covers the root.

`xdl.effectiveJson` and `xdl.contributionsJson` evaluate the open text of the document when they
are asked, so a client can send `didOpen` and the command with nothing between them.
`xdl.catalogJson` takes any URI, open or not. A JSON command that has no answer fails the request,
and returns no payload (`docs/specs/language-server.md` §6.3):

| Error code | Message | When |
|---|---|---|
| `InvalidParams` | `missing document uri argument`, `missing build root argument` | the argument is missing |
| `RequestFailed` | `no effective definition for this document` | the document is not open or not a `.xdl`, or its evaluation gives no effective definition, as after a parse error or with no root for its head |

## Initialization options

The options are the `initializationOptions` of `initialize`, a JSON object. An option that is
absent, or not of its type, takes its default.

| Option | Default | Effect |
|---|---|---|
| `semanticTokens` | `false` | advertise and serve semantic tokens |
| `inlayHints.defaults` | `false` | a chip at a record's `}` that lists the defaulted properties with no value written in the configuration |
| `inlayHints.branches` | `false` | the branch that structural inference chose, after the `{` of an anonymous record at a union type |
| `inlayHints.refinements` | `false` | the constraint of a refinement type after each value written with one, such as `in 1..65535` |
| `inlayHints.extensions` | `false` | `+ext …` at a record's `}`, the extensions that apply to it and are not active |
| `inlayHints.composition` | `false` | chips after a composed property written in the configuration: its origins, removals and poisons |
| `inlayHints.preserveLocations` | `false` | a part of a hint navigates through its `location` of LSP 3.17, and not through `xdl.gotoLocation` |
| `inlayHints.tooltipFormat` | `plaintext` | `markdown` sends the tooltips of the parts as markup; any other value is `plaintext` |
| `eagerDiagnostics` | `false` | also evaluate the closed configurations that a synced universe claims, at each rebuild of their universe, and publish their diagnostics |
| `syncMayBeStale` | `false` | send the notification `xdl/syncMayBeStale` in place of the warning that a sync may be stale, and then for each later edit, save and change on disk of a settings file too, for a client that offers or runs the sync itself (`docs/specs/language-server.md` §8) |
| `provenance.codeLens` | `false` | a lens on each composed property written in the configuration, which runs `xdl.explainValue` |
| `provenance.documentLens` | `false` | a "Show Effective Definition" lens at the top of each configuration |
| `suppressReadOnlySchemaDiagnostics` | `true` | publish no diagnostics for the read-only schemas that a manifest supplies; a registry error they cause is still reported on the configurations it breaks |

The server advertises inlay hints only when one class is on. It reads the options once, at
`initialize`, and ignores `workspace/didChangeConfiguration`; a client restarts the server to change
them. A server extension reads options of its own (see "Server extensions").

Some client capabilities change what the server does:

| Capability | Effect |
|---|---|
| `workspace.inlayHint.refreshSupport` | the server asks for the hints again after a change that no edit of the document shows, such as a rebuilt schema; only a client that sends `false` gets no request |
| `workspace.semanticTokens.refreshSupport` | the same for semantic tokens, after a rebuild that reaches an open schema; only a client that sends `true` gets the request |
| `workspace.workspaceEdit.documentChanges` | a rename's edits carry the version of each document |
| `documentChanges` with the `create` resource operation | "Add Reaction" creates its Java file in the edit, and the client writes an effective view |

## The workspace and its schema universes

Each document is served from a universe: a set of schemas, built into one registry, that a group of
documents resolves against.

With no manifest, the workspace is one universe. Its schemas are the `.xdls` files that git lists
in each workspace folder, tracked or untracked but not ignored. Outside a git work tree, or when
git fails, they are every `.xdls` file under the folder, skipping the directories `.git`, `.gradle`,
`build`, `node_modules`, `out` and `target`. A packed copy under `META-INF/xdl` is never taken.
Every `.xdl` evaluates against that universe.

A schema opened from elsewhere, such as outside the folders or ignored by git, joins the universe
while it is open. When it is closed, its unsaved edits are dropped, and it leaves the universe 30
seconds later unless an open document still uses it, or at once when it has no file on disk. In a
session with no workspace folder, it stays while its file exists. The full rule is
`docs/specs/language-server.md` §5.

Once a build is synced (next section), the universes follow the build:

- The `settings.gradle.xdl` and `build.gradle.xdl` scripts of a build resolve against the
  build-scripts universe of that build. Each build of a composite has its own.
- The schemas and plugin descriptors in the schema directory of a plugin project, `src/main/xdl`
  by default, resolve against the plugin-sources universe of the project. A schema added to that
  directory joins it with no new sync.
- A schema that another build of the workspace uses is read from its source file, and is served as
  part of its own project. Go to definition lands there, an edit there reaches the configurations
  that use it, and a rename covers them, closed scripts included.
- A file in a directory below another `settings.gradle*` file belongs to that nested build. When
  the sync did not model it, the file is served from the workspace universe, and no diagnostic says
  so.

What each universe holds is computed by the sync; see the README of the sync,
`platforms/dsl/xdl-sync/README.md` of gradle/gradle. A schema
that a manifest marks read-only, such as the bootstrap schema, refuses a rename, with the reason.
So does a schema the scan found that the server's process cannot write. Formatting and code actions
do not refuse a read-only schema today.

## The manifest and the sync

The server never runs Gradle. It reads the files that the `xdl-gradle-sync` program writes under
`<build>/.gradle/xdl/`, for each workspace folder: the manifest
`lsp/multiverse-v<N>.manifest` with the highest `N`, and the universe files it lists. Run the sync
on the directory that you open as the workspace folder:

```sh
xdl-gradle-sync sync /path/to/your/build
```

Its README, `platforms/dsl/xdl-sync/README.md` of gradle/gradle, gives its options and the files
it writes, and `docs/specs/multiverse-manifest.md` the format. Run it again after a change to what
the build resolves, such as a plugin applied or a dependency added.

The server loads a new manifest on its own. It watches each workspace folder's `.gradle/xdl/lsp`
directory, and checks it every 5 seconds even when no file event comes. It also reloads when the
client reports a change to a manifest through its file watchers, and on the `xdl.refreshSchemas`
command. A reload of an unchanged manifest rebuilds nothing.

Without a manifest, the server serves the workspace universe of the previous section. A universe
file that is missing, unreadable or of another format version is skipped with a warning in the
log, and the other universes are served.

## The socket server

`xdl-lsp --socket <path>` runs one server for every client of the socket, so that its universes
stay built from one connection to the next. `xdl-lsp-client` derives the socket path of a workspace
and starts the server when none listens; its [README](../xdl-lsp-client/README.md) gives the path.

- It serves one connection at a time. A client that connects meanwhile waits.
- A connection that sends nothing within 30 seconds is closed. A connection is served for 10
  minutes at most.
- A connection's `initialize` and `initialized` set up the workspace again, and scan its folders,
  which reads the edits made on disk since the last connection.
- `exit` ends nothing. The server closes the documents that a connection left open when it ends,
  and writes a line about them on standard error.
- The server advertises `textDocument/diagnostic`. A configuration is evaluated when the client
  pulls its diagnostics, and not at its `didOpen` or `didChange`.
- It watches no client process and registers no file watchers. Its own watch of the manifest
  directories runs as in the stdio server.
- A socket file left by a crashed server is removed and bound again. A path that a live server
  owns is left alone (exit `0`). The socket file is deleted when the server stops.

## Logging

The server's log goes to the client as `window/logMessage`. How a client shows that channel is up
to it, and a socket server has no client that shows it. A log file shows the same lines, with
either form:

```sh
xdl-lsp --log-file /tmp/xdl-lsp.log
XDL_LSP_LOG_FILE=/tmp/xdl-lsp.log xdl-lsp
```

The file's parent directories are created. The file is appended to across restarts, and each line
is flushed as it is written, so `tail -f` follows it. The first line names the process id. A path
that cannot be opened prints `xdl-lsp: cannot open log file <path>: <reason>` on standard error,
and the server starts with no log file. The `window/showMessage` messages go to the file too,
prefixed with `showMessage: `.

Each line is `<yyyy-MM-dd'T'HH:mm:ss.SSS> <INFO|WARN> <message>`, in local time. The further lines
of a message are indented by four spaces. After a sync, look for lines like these:

```
2026-08-22T10:13:55.078 INFO manifest-watch: watching /path/to/build/.gradle/xdl/lsp
2026-08-22T10:14:07.311 INFO manifest-watch: manifest change under /path/to/build/.gradle/xdl/lsp — reloading universes
2026-08-22T10:14:07.402 INFO multiverse: multiverse-v7.manifest → 2 universe(s) under /path/to/build
      · build-scripts 'root build scripts': 1 selector(s), 5 member(s), pluginDefaults=[com.example.alpha]
      · plugin-sources ':build-logic schemas': 1 selector(s), 1 member(s)
```

The `manifest-watch:` lines come from the server's own watch, whose `watching` line appears once
the directory exists. A reload that the client's file watchers asked for logs
`multiverse: watched manifest changed — reloading universes`, and one sync can log both. The name
of the manifest tells which generation was loaded. `pluginDefaults=[…]` lists the applied plugins
whose defaults the universe serves. With no such line after a sync, run `xdl.refreshSchemas`.

## Editors

The editor packages under `editors/` start the server: `editors/code` (VS Code), `editors/emacs`,
`editors/nvim` and `editors/intellij`, through the LSP4IJ plugin. Each README says how it is
installed and which options it sends.

## Server extensions

A server extension adds commands, value completions, notifications and initialization options of
its own. The server finds the extensions on its classpath with `ServiceLoader`, and advertises an
extension's commands only while it is present. The install image of this module carries one, the
edit planner (commands `xdl.editorModel`, `xdl.editorModelDump`, `xdl.planEdit` and
`xdl.planEdits`), which `xdl-lsp-client` runs for its structured edits. The server in the `tools`
directory of a Gradle distribution with XDL support carries two more: the completion of class names
in a `ClassRef` value (option `classRefCompletion`) with the class fields of the visual editor's
model, and the visual editor's notification (option `editorModelChanged`). The server that the
IntelliJ plugin bundles carries only the second.

The server announces the features of its extensions in its answer to `initialize`, under
`capabilities.experimental`, as `{"xdl": {"features": {...}}}`: a map from the name of each feature
to its version, such as `{"editPlanner": 1}` for the install image of this module. The three
extensions above announce `editPlanner`, `classRef` and `editorModelChanged`. A feature's version
rises only with a change that breaks a client of it, and a client requires the version that it
speaks. Two extensions that announce one feature at two versions stop the server at its start.

## Install

`./gradlew :xdl-lsp:installDist` builds the install image, whose launcher is
`lsp/xdl-lsp/build/install/xdl-lsp/bin/xdl-lsp`. Put its `bin` directory on `PATH` to run the
program as `xdl-lsp`, the name that `xdl-lsp-client` starts when no launcher is beside it, and that
the Emacs, Neovim and VS Code packages start when the build's Gradle gives them no server
(`docs/specs/server-discovery.md`). The IntelliJ plugin bundles a server of its own, for the same
case. A Gradle distribution with XDL support has the launcher in its `tools/bin`. This build publishes the
program's jar and its test fixtures as `org.gradle.xdl:xdl-lsp`, with no launcher.

The launcher runs on Java 17 or later, taken from `JAVA_HOME`, else from `PATH`. Without one, it
prints an error on standard error and exits with `1`.

## For maintainers

The design facts are in the comments of `src/main/kotlin/xdl/lsp/`, each at the declaration that
makes it true. The portable half of the server, completion, semantic tokens and the hovers of a
declaration, is `:xdl-lsp-core`, whose [README](../xdl-lsp-core/README.md) is the table of its
homes. The program has no usage
text, so no test holds the usage above equal to the code; `main` in `Main.kt` is its home.

| Fact | Home |
|---|---|
| The command line, the exit codes, and why a socket server that finds a live one exits with `0` | `main` in `Main.kt` |
| The socket server: one connection at a time, the time limits, the close of a connection's documents, the bind that removes a stale socket | `SocketServer` and `ConnectionScope` |
| Each behavior in which the stdio and the socket server differ, and why | `ServerEnvironment` |
| The log file and its format, and what reaches it | `FileLog`, `LogPublisher` and `WindowClient` |
| The initialization options and the client capabilities read at `initialize` | `XdlLanguageServer.initialize` and its region "Initialization options", and the fields of the region "Client options and capabilities" of `Coordinator` |
| The capabilities and the built-in commands | `Capabilities.build` and `Capabilities.BUILT_IN_COMMANDS` |
| The commands and their arguments | `ExplainCommands`, `InlayHintCommands`, `ReactionCommands`, and the region "Commands" of `Coordinator` |
| The JSON exports, their format version and its rule, their failures, and why two of them evaluate on the writer | `docs/specs/language-server.md` §6; `ExplainCommands.EXPORT_FORMAT`, `ExportFailure`, the region "JSON exports" of `Coordinator`, and the serializers in `json/` |
| The writer and the threads, the order in which requests are answered, their waits and time limits, the requests answered from the sent text, the rebuilds and the eager pass | `docs/specs/language-server.md` §1 to §3; the doc comment of `Coordinator`, `CoordinatorGate`, `Answers` and `SentText` |
| The evaluation cache, the last good tree and the current tree, and which readers take which | `docs/specs/language-server.md` §4; `CoordinatorCaches` and `CachedEval` |
| The universes: the routing of a document, a universe and its build, the cache shared by identical universes, and the selectors and the members of a context | `ContextSet`, `SchemaContext`, `Universe` and `UniverseCache`, with `ContextManifests.kt` |
| The mapping of a manifest onto the routing, the watch of the manifests, and the loads | `MultiverseLoader`, `ManifestWatcher`, and the region "Multiverse manifest transport" of `Coordinator`; the format is `docs/specs/multiverse-manifest.md` |
| The scan of a workspace folder for schemas | `internal/SchemaSources.kt` and `internal/Glob.kt` |
| When a closed schema stays in the pool, is read again or leaves it | `docs/specs/language-server.md` §5; `Coordinator.settleClosedSchema` and the region "Discovered schemas and closed-schema eviction" |
| The classes of a document and what each is served | `DocClass` |
| The effective view and its sidecar | `docs/specs/effective-view.md`, and `EffectiveViewFiles` with the `EffectiveView*` declarations |
| The reads of a defaults cell by position | `DefaultsPosition`; `docs/specs/composable-defaults-spec.md` §7.2 |
| The hover, goto, find-references and rename of a configuration, by the lane over the cached tree and the lane over the text | `EffectiveValueFinder` and `NamedElementFinder`, with `HoverProvider`, `DefinitionProvider`, `OwnerResolver`, `AnonymousRecordResolver`, `FindReferences`, `Rename` and `CursorTarget` |
| Which name is spelled by a rule head, for a rename | `RenameFacet` and `AstWalk.ruleHeadFacet`; the last segment of a qualified head is `docs/specs/defaults-as-typed-data.md` §3.1, and that of a qualified top-level head `docs/specs/root-block-names.md` §2.1, with the other positions at which a shared block name is read in its §6.1 |
| The presets in navigation, the order in which a cursor is resolved to a preset, and the reading of a head by position | `docs/specs/presets-spec.md` §10, with the open question of the definition site in §7; `PresetSupport` |
| Plugin descriptors: the role that makes a document a descriptor, the two spellings of its head and the root that its rules are read against, the checks that are also made by the build of the plugin, in the same words, and the composition of the defaults of a descriptor with those of the plugins declared in it | `DescriptorRole`, `ReactionBinding`, `PluginAuthoring` and the region "Plugin-authoring overlay" of `Coordinator`; the sentence of a `ClassRef` diagnostic is `docs/specs/conventions-charter.md` §3.2, and the live `plugins` list of a descriptor `docs/specs/presets-spec.md` §15.1 |
| The hover and goto of a schema, its type hierarchy and its outline, and how a `for` target is shown or read by each | `SchemaNamedElementFinder`, `SchemaHoverProvider`, `SchemaDefinitionProvider`, `TypeHierarchyProvider` and `SchemaDocumentSymbols`; `docs/specs/extension-targets.md` §6 |
| The `///` doc references of a schema, as they are read by find-references and rename | `docs/specs/xdls-doc-references.md` §5; `DocReferenceRefs` and `DocReferenceIndex` |
| The caches of the semantic tokens and their refresh after a rebuild | `Coordinator.semanticTokensCache`, `SentDocuments` and `Coordinator.refreshSemanticTokensAfterRebuild`; the tokens are `:xdl-lsp-core`'s |
| Each quick fix and refactor | its `*QuickFix`, `AddReactionAction` and `ComposeAsRefactor` |
| The inlay hints, their classes and their navigation | `InlayHintProvider` and `InlayHintCommands` |
| The extension point and what an extension may do | `ServerExtension` in `extension/ServerExtension.kt` |
| The announcement of the features of the extensions, the rule of their versions, and the failure of two versions of one feature | `docs/specs/language-server.md` §7; `Capabilities.announcement` and `ServerExtensions.features` |
| The version that the server reports at `initialize`, and the resource it reads it from | `SERVER_VERSION` in `XdlLanguageServer`, and `serverVersionProperties` in `build.gradle.kts` |
| Why the test task depends on `installDist` | `build.gradle.kts` |

`./gradlew :xdl-lsp:test` runs the specs of `src/test/kotlin/xdl/lsp/`, most of them in process.
What each checks is in its doc comment. The test task builds the install image first, since
`LauncherSmokeSpec` runs the launcher and `EditorFreePackageSpec` reads the image. The test fixtures in
`src/testFixtures/kotlin/xdl/lsp/support/` are used by these tests and by those of other modules. The
server is driven in process by `ServerFixture`, `InProcessClient`, `ExtensionFixture` and
`SyncedBuildFixture`. `WebAppFixture` holds a schema and its configurations, shared by the tests that
validate through the server, and a test that binds a socket takes its directory, with a short path,
from `SocketDirs`.
