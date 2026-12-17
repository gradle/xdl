# One IntelliJ plugin for XDL: the LSP4IJ setup packaged so that nothing is configured by hand

Status: built. The plugin is a standalone build at `editors/intellij/plugin/` (§4.1, §7), which CI
tests and packages (§6, "CI"). Users install its zip from disk, from a GitHub release, since it has
no Marketplace listing (§1). The research behind it was done against LSP4IJ 0.21.0, the IntelliJ
Platform Gradle Plugin 2.19.0, and two plugins that use the same model: Red Hat's Quarkus Tools,
which bundles a JVM language server, and Open Liberty's Liberty Tools. It found no hard blocker, and §6 lists the risks
with how the plugin handles each.

The document gives each decision with its reason, and the alternative it was chosen over where the
repository records one. Where the code does not meet the design today, the section says so and
names the `TODO` that marks the work. `editors/intellij/README.md` is the user documentation of the
plugin and of the manual route of §2, and `editors/intellij/plugin/README.md` is the documentation
of the plugin's build.

## 1. What it is

Without the plugin, an IntelliJ user runs `xdl-lsp` as a user-defined language server of LSP4IJ.
The user installs LSP4IJ, builds the launcher and puts it on `PATH`, registers the server in the
settings, and adds two file-name mappings. The user then pastes the initialization options as JSON,
and restarts the server after each change of them. `editors/intellij/README.md` describes this
manual route, and §2 lists its steps.

LSP4IJ has a second model for this case, a dependent plugin. It declares
`<depends>com.redhat.devtools.lsp4ij</depends>` and registers the server through LSP4IJ's extension
points (§3). Every manual step has a counterpart in that model. The plugin starts the server of the
project's Gradle distribution, or a server that ships inside it, and the IDE's own Java runtime runs
either (§4.2). The user installs one plugin, and IntelliJ offers to install
LSP4IJ with it (§6, "Distribution"). The `.xdls` and `.xdl` files then work when they are next
opened.

The plugin has no Marketplace listing. The project distributes it as a zip, attached to a GitHub
release, that users install from disk, so the build has no signing, no publishing task, no
Marketplace icon and no listing metadata.
§6, "Distribution", lists what a listing would add.

## 2. What the user configures without the plugin

The steps below are those of the manual route in `editors/intellij/README.md`. The plugin takes
over each of them but two: the IDE's own switches, and the restart after a change of the options
(§4.3). The options are those that `XdlLanguageServer` in `:xdl-lsp` reads, and
`editors/code/extension.js`, the VS Code client, sends most of them too.

- **The server.** `./gradlew :xdl-lsp:installDist` builds
  `lsp/xdl-lsp/build/install/xdl-lsp/bin/xdl-lsp`, which the user puts on `PATH` or links to. It is
  a Gradle `application` start script over the jars of the server and its xdl modules, LSP4J 1.0.0,
  Gson and the Kotlin stdlib. It needs a Java 17 or later runtime, from `JAVA_HOME` or `PATH`.
- **LSP4IJ**, from Marketplace, with a restart of the IDE.
- **The server's definition.** The name is `xdl-lsp`, and the command is `xdl-lsp`. The command is
  an absolute path when the `PATH` that the IDE inherited lacks the launcher, which is the first case
  of the README's troubleshooting.
- **The mappings.** The file-name pattern `*.xdls` maps to the language id `xdls`, and `*.xdl` to
  `xdl`.
- **The initialization options.** `XdlLanguageServer` reads `semanticTokens`, `eagerDiagnostics`,
  `suppressReadOnlySchemaDiagnostics`,
  `inlayHints.{defaults, branches, refinements, extensions, composition, preserveLocations,
  tooltipFormat}` and `provenance.{codeLens, documentLens}`. Each is off when absent, except
  `suppressReadOnlySchemaDiagnostics`, which is on, and `tooltipFormat`, which is `plaintext`.
  `lsp/xdl-lsp/README.md` gives the effect of each. Two server extensions read
  `classRefCompletion` (§4.9) and `editorModelChanged` (`docs/specs/visual-editor-model.md` §12).
  The server of a Gradle distribution with XDL support carries both, the server that the plugin
  bundles carries only the second, and the regular `xdl-lsp` package carries neither.
  `extension.js` sends every key that `XdlLanguageServer` reads except
  `suppressReadOnlySchemaDiagnostics`. Two of its defaults differ from the server's:
  `preserveLocations` is true and `tooltipFormat` is `markdown`.
- **The IDE's own switches.** Inlay hints and Code Vision are on, under
  Settings | Editor | Inlay Hints.
- **A restart** of the server after each change of the options, from LSP Consoles in the Language
  Servers tool window.
- **The gap.** The manual route has no Find Action entry and no keymap path to
  `xdl.showEffectiveDefinition` and `xdl.explainValue`. The option `provenance.documentLens` exists
  to give the first a lens that the user can click.

## 3. What LSP4IJ offers a dependent plugin

Everything below is documented in LSP4IJ's `docs/DeveloperGuide.md` / `docs/LSPApi.md` and
verified against the sources on `main`.

- **Server registration.** `<server id="xdl" name="…" factoryClass="…">` under
  `defaultExtensionNs="com.redhat.devtools.lsp4ij"`; the factory implements
  `LanguageServerFactory` and returns a `StreamConnectionProvider`.
- **Mappings without a file type.** `<fileNamePatternMapping patterns="*.xdls" serverId="xdl"
  languageId="xdls"/>` — the documented way to bind extensions IntelliJ has no file type for,
  and byte-for-byte what the README has users type into the Mappings tab. Files stay plain text,
  which is what LSP4IJ's semantic-token highlighting expects by default.
- **Launching a bundled JVM server.** `JavaProcessCommandBuilder(project, serverId).setCp(…)
  .create()` builds `java [-agentlib:jdwp…] -cp …`; `computeJavaPath()` is
  `System.getProperty("java.home") + "/bin/java"`, i.e. **the IDE's own JBR**. It also adds the
  debug agent when the project's settings of the server hold a debug port, a field that the
  server's Debug tab shows only for a user-defined server. Quarkus Tools locates its server jars
  with `PluginPathManager.getPluginResource(getClass(), "lib/server/…")`.
- **Initialization options.** `StreamConnectionProvider.getInitializationOptions(VirtualFile
  rootUri)` is what `LanguageServerWrapper` puts on `InitializeParams` — the one hook. For a
  plugin-declared server, LSP4IJ additionally shows an *Initialization Options* field in the
  Configuration tab of the server's settings **only if** the factory returns a
  `LanguageServerSettingsContributor` whose `ServerInitializationOptionsContributor.getDefaultInitializationOptionsContent()` seeds it
  (`LanguageServersRegistry` copies the default into `GlobalLanguageServerSettings` when the
  stored content is blank). It does **not** send that content by itself: the provider reads it
  back through
  `GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(id)
  .getLanguageServerInitializationOptions(project)`, which parses the JSON (and resolves
  `$PROJECT_DIR$`-style macros). A JSON schema can be attached only to the *Configuration* tab
  (`ServerConfigurationContributor`), not to initialization options.
- **Commands.** `CommandExecutor.executeCommand(new LSPCommandContext(command, project)
  .setPreferredLanguageServerId("xdl"))` dispatches `workspace/executeCommand` to our server —
  a library call meant for a plugin's own `AnAction`. Two actions close §2's gap for good.
- **Semantic token colors.** The default `SemanticTokensColorsProvider` maps the standard token
  types onto the IDE color scheme (that is what colors highlighting today); a
  `<semanticTokensColorsProvider serverId="xdl" class="…"/>` can refine it later.
- **Lifecycle.** `LanguageServerManager.getInstance(project).stop/start("xdl")` restarts the
  server after a settings change; `LanguageServerEnablementSupport` on the factory controls the
  enabled flag; an optional `ServerInstaller` exists but is moot for a bundled server.
- **Dependency mechanics.** `<depends>com.redhat.devtools.lsp4ij</depends>` in `plugin.xml`
  and `intellijPlatform { plugin("com.redhat.devtools.lsp4ij:0.21.0") }` in Gradle. Marketplace
  installs the dependency automatically on install of the dependent plugin — Liberty Tools'
  user guide: "LSP4IJ is automatically installed from the JetBrains Marketplace when Liberty
  Tools is installed." A missing dependency at load time shows the IDE's red "install required
  plugins" banner.

## 4. Design

### 4.1 One plugin, one build

- **The plugin.** Its id is `org.xdl.ide` and its name "XDL". The id does not contain the word
  "intellij", which the structure check of IntelliJ plugins rejects in an id. The plugin depends on
  `com.intellij.modules.platform` and `com.redhat.devtools.lsp4ij`, and optionally on
  `com.intellij.java` (§4.9) and `com.intellij.gradle` (§4.2). Its since-build is 262, IntelliJ
  IDEA 2026.2, and it has no
  until-build. The since-build follows the IDE that the plugin compiles against, since the plugin's
  Kotlin is compiled against the stdlib that this IDE bundles (§6, "Kotlin"). LSP4IJ 0.21.0 itself
  accepts since-build 242 and later.
- **A standalone build at `editors/intellij/plugin/`.** The root build of the repository neither
  includes the plugin's build nor names it, for the reason that the `Deliberate:` of
  `editors/intellij/plugin/settings.gradle.kts` gives. A separate build makes that isolation
  structural: the settings of the root build never evaluate the plugin's build script, so nothing of
  IntelliJ reaches a classpath of the root build. Two shapes lost:
  - A subproject of the root build, always included. In the gradle/gradle composite, it put the
    buildscript classpath of the IntelliJ Platform Gradle Plugin under gradle/gradle's dependency
    verification (§6, "The gradle/gradle composite").
  - A subproject included only when the root build is the root of its build (a
    `gradle.parent == null` guard). The isolation then depended on a flag, and the guard was
    rejected as a hack.
- **What the split carries.** The versions of the plugin's build are in a catalog of its own,
  `editors/intellij/plugin/gradle/libs.versions.toml`, which shares nothing with the root build's
  catalog. The root build's catalog has no entry for an IDE. The plugin build's `gradle.properties`
  sets the flags of the root build, the configuration cache and isolated projects. As the root of
  the composite, the plugin build sets them for the included root build too, which would otherwise
  run without them.
- **The project.** The build applies `java`, the Kotlin JVM and Compose compiler plugins, and the
  IntelliJ Platform Gradle Plugin 2.20.1, and no convention plugin of the root build. Its toolchain
  is Java 25 (§6, "Toolchain"). The IntelliJ Platform Gradle Plugin is clean under isolated projects
  and the configuration cache for this use. The comment at the `PrepareSandboxTask` configuration in
  `editors/intellij/plugin/build.gradle.kts` gives the one rule that the configuration cache sets
  there.
- **The server, its extension and the visual editor's modules come from the root build.** The
  plugin's settings include the root build with `includeBuild("../../..")`, and Gradle substitutes
  four of its projects for the coordinates that the plugin's build names, `org.gradle.xdl:xdl-lsp`,
  `xdl-lsp-editor`, `xdl-editor-model` and `xdl-editor-presentation`. The build
  resolves the install image of `:xdl-lsp` (its `xdl.tooling-distribution` variant) and the
  `serverExtensionElements` variant of `:xdl-lsp-editor` through `xdlVariantFiles`. No part of the
  plugin's build names a project of the Gradle integration.
  That function repeats the consumer configuration of `ToolingDistribution.installImage` by value,
  since a build cannot call the `buildSrc` of another. A usage copied wrong fails the resolution with
  "no matching variant". The two modules of the visual editor are ordinary dependencies of the
  plugin's classloader, without the Kotlin stdlib. Building the plugin builds the server, with no
  path into a `build/install` directory.
- **Two languages.** The wiring of LSP4IJ is Java, in the package `org.xdl.ide`: the server factory,
  the connection provider with the discovery of the server, the settings contributor, the completion
  and formatting features, the gates of the features of the server (§4.13), the language client and
  the command actions. The editor features are Kotlin (§6, "Kotlin"): the line
  comments, the symbol literals, the file types, the `ClassRef` completion and the Visual tab. The
  reason for keeping the wiring in Java is not recorded. The Visual tab uses the Compose and Jewel
  that the platform bundles, and the plugin ships neither.
- **The version** is `xdlIntellijPluginVersion` in the build's `gradle.properties`, whose comment
  says what IntelliJ compares it with and when a maintainer raises it. It is in `plugin.xml` and in
  the name of the zip.

### 4.2 Finding, bundling and launching the server

The plugin starts one of four servers, by the rule that the editors of the repository share
(`docs/specs/server-discovery.md`). `XdlServerDiscovery` holds the order, and
`XdlServerConnectionProvider` reads its inputs from the IDE at each start of the server:

1. The program that the setting names, Settings | Advanced Settings | XDL | Language server program
   (`xdl.server.path`), such as the `bin/xdl-lsp` of an install image built from this repository.
   A setting that names no file fails the start, with a message in the LSP console that names the
   setting.
2. `tools/bin/xdl-lsp` (`xdl-lsp.bat` on Windows) in the Gradle home of a Gradle build that the
   project links. The IDE's Gradle plugin gives the home, from `GradleSettings` and
   `GradleInstallationManager.getGradleHomePath` (IntelliJ IDEA 2026.2). The plugin reads them
   through its extension point `org.xdl.ide.linkedGradleBuilds`. Its only implementation,
   `IdeLinkedGradleBuilds`, is registered by `xdl-gradle.xml`, which the platform loads only where
   the Gradle plugin is installed (`<depends optional="true">`). `GradlePluginIsolationTest` checks
   that no other class imports the Gradle plugin.
3. When the IDE gives no home, as for a project with no linked build, or a wrapper whose distribution
   is not downloaded yet, the plugin asks the build's wrapper, as `docs/specs/server-discovery.md`
   specifies: the nearest `gradlew` at or above the root of the linked build, or of the project's
   base path when no build is linked, runs `--quiet --print-tools-path`, and the plugin starts
   `bin/xdl-lsp` under the directory that it prints. `GradleToolsQuery` reads the answer and keeps it
   for the IDE session by the build's `distributionUrl`, by the rules of that spec. A first run can
   download the distribution. One rule is the plugin's own: a wrapper that does not exit within ten
   minutes is stopped, its answer is a failure, which the plugin does not keep, and the next start of
   the server asks again. The run blocks the start of the server, which LSP4IJ runs on a pooled
   thread, and the limit frees that thread.
4. The server bundled in the plugin.

Two rules of `docs/specs/intellij-agent-integration.md` add to this order. A Gradle home whose
start script of the server is not executable sends the plugin to the wrapper of step 3, whose
answer sets the permission (§1.2 there). After a Gradle sync that ends with success or with a failure, the plugin
runs the rule again, and restarts the server when its program changed (§3 there).

- **Trust.** Steps 2 and 3 run a program that the repository chooses: the wrapper, and the
  distribution that its `distributionUrl` names. The plugin takes them only in a trusted project
  (`TrustedProjects.isProjectTrusted`), and starts the bundled server in any other.
- **What the bundled server lacks.** It carries no server extension of the Gradle integration, so it
  announces no `classRef`, and a `ClassRef` slot offers no class names, in the text (§4.9) or in the
  Visual editor (`visual-editor-model.md` §5.1). When the plugin starts it because the project's
  Gradle has no XDL tools, a home without `tools/bin/xdl-lsp` or a wrapper whose answer is that its
  Gradle has none, the gate of `classRef` says so in a balloon (§4.13). A wrapper that fails gives no
  balloon, and its failure is in `idea.log`. A project without a Gradle build gets no balloon. The
  plugin writes each step of the rule in `idea.log`, and the server it starts on two lines that start
  with `xdl-lsp command:` and `xdl-lsp source:`. How the plugin and a server of another version agree
  on the features they share is §4.13.
- **The Java runtime.** Every server runs on the IDE's runtime, the JetBrains Runtime 25 of IntelliJ
  IDEA 2026.2, and the user needs no JDK. The server's bytecode is Java 17, and the tools of a Gradle
  distribution need Java 17 or later. A program, of the setting or of a Gradle distribution, is a
  start script of Gradle's `application` plugin, which takes its Java from `JAVA_HOME`, else from
  `PATH`, and checks no version. The plugin starts it with `JAVA_HOME` set to the IDE's runtime, and
  runs the wrapper of step 3 with the same `JAVA_HOME`. The IDE's runtime is always present and
  recent enough, where the `JAVA_HOME` or the `PATH` that the IDE inherited can lack a Java or name
  an older one. With the timing trace on, the plugin passes its JVM option in `XDL_LSP_OPTS`.
- **The bundle.** `prepareSandbox` copies the `lib/` of the install image into `<plugin>/lib/server/`,
  with the jars of the server extension `:xdl-lsp-editor` beside them. The server finds an extension
  on its classpath. Only the jars directly under `lib/` join the plugin's classloader, so IntelliJ
  loads nothing of `lib/server/`. The server's LSP4J 1.0.0 must never meet LSP4IJ's LSP4J on one
  classpath, which fails with a `ClassCastException`, as LSP4IJ's developer guide warns. Quarkus
  Tools uses the same layout.
- **The process.** `XdlServerConnectionProvider` extends `ProcessStreamConnectionProvider`. For the
  bundled server, its classpath is every jar in `lib/server/`, its command comes from
  `JavaProcessCommandBuilder(project, "xdl")`, and its main class is `xdl.lsp.MainKt`, which serves
  over stdio when the command has no `--socket`. For a program, the command is the program. The
  working directory is the project's base path. The command is assembled in `start()`, which LSP4IJ
  runs on a pooled thread, for the reason of the `Deliberate:` of the class: a missing or empty
  `lib/server/`, or a setting that names no file, shows in the LSP console with a message that names
  the fix.

### 4.3 Settings

- `XdlSettingsContributor` seeds the Initialization Options of the server. The field is in the
  Configuration tab of the server's settings, under
  Settings | Languages & Frameworks | Language Servers | XDL Language Server. The seed holds
  every option that `XdlLanguageServer` reads except `suppressReadOnlySchemaDiagnostics`, and the
  options of the two server extensions, `classRefCompletion` and `editorModelChanged` (§2).
  The doc comment of `XdlSettingsContributor` gives each value that differs from the server's
  default, with the reasons that it records, and its `Deliberate:` says why
  `inlayHints.preserveLocations` stays false.
- The seed leaves out `suppressReadOnlySchemaDiagnostics`, which the server reads with the default
  true. A user who adds the key by hand gets its effect, but the field does not show it. Whether the
  seed should hold it is an open question for the team. `XdlSettingsContributorTest` compares the
  keys of the seed with sets that the test writes, so a key that the server comes to read fails no
  test.
- The provider reads the options back, as §3 describes, and adds each top-level key of the seed
  that the saved options lack (`XdlServerConnectionProvider.withDefaults`). A key that a later
  version of the plugin seeds then reaches a server whose options the user saved before. When the
  saved content is blank, the provider sends the seed. When it is not valid JSON, the provider sends
  the seed and writes a warning in `idea.log` that names the field, since LSP4IJ reports no parse
  error. A broken edit then gives the defaults and not a server that does not start.
- LSP4IJ 0.21.0 does not restart the server when only the initialization options change.
  `LanguageServerSettings.updateSettings` in LSP4IJ fires its change event for the other settings,
  and not for that one, so an edit takes effect at the next start of the server. This is read from
  LSP4IJ's source and not run.
- The program of the server is not an option of the server. LSP4IJ shows no command field for a
  server that a plugin declares, so the program is an advanced setting of the IDE, Settings |
  Advanced Settings | XDL | Language server program (§4.2). It is one value for every project, and
  it is empty unless the user sets it.
- LSP4IJ validates JSON against a schema only for the server's configuration
  (`ServerConfigurationContributor`), and not for the initialization options. A schema with the
  descriptions of `editors/code/package.json` would need a change of LSP4IJ, or settings that the
  server reads through `workspace/configuration`. Neither is done.

### 4.4 Actions

- Show Effective Definition runs `xdl.showEffectiveDefinition` with the arguments `[uri]`. Explain
  Value at Cursor runs `xdl.explainValue` with `[uri, line, character]`, zero-based. They are the
  twins of the commands of the VS Code client. Both are in the Tools | XDL submenu and in the editor's
  popup menu, and are enabled and shown only in an editor of a file whose name ends in `.xdl`. Find
  Action reaches them, and a user can bind them to keys.
- Both dispatch through LSP4IJ's `CommandExecutor` with `setPreferredLanguageServerId("xdl")`, the
  same round trip as the click on a lens. The server is unchanged, and `provenance.documentLens` is
  optional in IntelliJ. When no running server accepts the command (`LSPCommandResponse.exists` is
  false), or the command fails, a balloon of the plugin's `XDL` notification group says so.
- Sync Schemas, in the Tools | XDL submenu, runs `xdl-gradle-sync` for each linked Gradle build
  (`docs/specs/intellij-agent-integration.md` §5.2). It is enabled when the project has a tools
  directory, with or without an `.xdl` editor, so the submenu then shows with no `.xdl` editor too.
- The Tools | XDL submenu also holds the two actions of the Visual tab, Open in Visual Editor and
  Split Visual Editor Vertically (`docs/specs/visual-editor-ux.md` §2). The submenu is `compact`, so
  it hides itself when no `.xdl` editor is active. The code does not meet this rule today. Split
  Visual Editor Vertically is enabled in every context, so the submenu shows it, and itself, with no
  `.xdl` editor, and the action shows in the popup menu of every editor (the `TODO` at
  `ToggleVerticalSplitAction`).

### 4.5 Indentation on Enter

Enter in a `.xdls`/`.xdl` file indents the new line as the canonical formatter lays the file out,
two spaces per level. The new line gets:

- one level deeper than the previous non-blank line, when that line leaves a `{` or `[` open;
- the indent of the previous non-blank line, otherwise;
- one level out, when the new line starts with a `}` or `]` that closes a block opened further up.

A bracket inside a string or after a `//` comment opens nothing. A line that opens and closes a
block counts for nothing. Enter between `{` and `}`, or between `[` and `]`, puts the caret on its
own indented line and the closer on the next line at the outer level. This is the shape the
platform gives Java. A `}` or `]` typed as the first character of a line also goes to the outer
level. Without the server, Enter keeps the column of the previous line in every case.

- The server decides the indent, from the text, through `textDocument/onTypeFormatting`. It
  advertises `\n` as the first trigger and `}` and `]` as the others. `OnTypeIndent` in `:xdl-lsp`
  holds the rule, and the request is answered from the text the client sent, with no wait for the
  writer.
- On Enter, LSP4IJ's `LSPServerSideOnTypeFormattingEnterHandler` sends the request after the
  platform has inserted the newline, with the caret position. It waits for the answer in a write
  action, for 500 ms at most, and applies the edits. The feature is on by default in LSP4IJ, and
  the plugin sets nothing.
- LSP has no field for the caret. LSP4IJ moves the caret by each edit that starts at or before it,
  measured on the text before any edit. For Enter between brackets, the server sends three edits in
  reverse document order: the closer line is inserted after the closer, the closer is deleted, and
  the caret line is indented. The caret then ends after the new indent. Another client can place
  the caret differently.
- After Enter in a `//` or `///` comment, the answer continues the comment instead of indenting the
  line. The new line gets the indent of the comment's line and the comment's marker. The rule is
  in `editor-line-comments.md` §2.
- The files are plain text to the platform. Its `EnterBetweenBracesHandler` declines them, and
  LSP4IJ's own enter-between-braces fix applies only to abstract file types and TextMate files. So
  the platform gives the new line the column of the previous line, and the server corrects it. The
  platform's `EnterAfterUnmatchedBraceHandler` still closes an unmatched `{`.
- Enter uses two spaces, not the indent options of the IDE. The formatter of the server ignores
  the tab size of the client and lays every file out at 2 spaces, and Enter follows the formatter.
  The server keeps the indent of an existing line as written, tabs included.
- Limits: until the server has started, and when it does not answer in 500 ms, Enter keeps the
  column of the previous line. A multi-line raw string is not tracked, so Enter inside one is
  indented as code. Reformat Code corrects the rest.
- Tests: `OnTypeIndentSpec` asserts the rule over the text, and the edits applied with the caret
  arithmetic of LSP4IJ 0.21. `LanguageServerSpec` asserts the capability and one request.

### 4.6 Accepting a completion in a symbol literal

A symbol literal (`:api`, `:com.example.GreetingPlugin`) is one token to XDL but not to the platform.
The word rules of the platform stop at its `:` and at its dots, so the plugin handles the acceptance
of an item there. The item replaces the literal, its `:` included, and writes the whole literal. It
never writes a stray or a second `:`, and it leaves nothing of what was typed. It follows the keys of
the platform:

- Matching: an item is matched against what was typed, with or without the `:`. For example, `:Gre`,
  `Gre` and `:com.ex` all find their items. The edit of a server item covers the literal from its `:`
  to the cursor, and LSP4IJ matches against that text. This includes a bare `:`. The completion probe
  of the server reads `d :|` as the value position of `d` with `:` typed so far, and not as a stray
  character before the next property of the body. A symbol item also matches its name without the
  `:`, for a member typed without one (`d ap|` gives `:api`).
- Enter: the item replaces the literal up to the cursor and keeps what follows it, as everywhere.
- Tab: the item also replaces the rest of the literal after the cursor, dots and dashes included
  (`:Gre|eting.Old` and Tab give `:com.example.GreetingPlugin`). The Tab of the platform stops at the
  end of a Java identifier, and the items of LSP4IJ replace nothing after the cursor. Both kinds of
  item replace the rest themselves. The class items (§4.9) do it in their insert handler. The
  symbol items of the server, that is, any item that writes `:` and a name, do it through
  `SymbolLiterals.symbolItem`. That decorator wraps LSP4IJ's item, which still writes the edit of the
  server. `XdlCompletionFeature` applies the decorator, and `XdlLanguageServerFactory.createClientFeatures`
  installs `XdlCompletionFeature`. Every other item goes through LSP4IJ unchanged.
- Typing more: while the list is open, a typed character narrows it. This includes a `.` where the
  name of the selected item continues with one. The platform does this, in `LookupTypedHandler`.
- Tests: `SymbolLiteralItemTest` (plugin) accepts symbol items with a stand-in for LSP4IJ's item,
  since LSP4IJ's item needs a running server. Like LSP4IJ's item, the stand-in is inserted directly
  and writes its text from the start of the edit to the cursor. `QualifiedHeadCompletionSpec`
  (`:xdl-lsp`) asserts the edit of the server, for a bare `:` too. LSP4IJ's item inside a running IDE
  is checked by hand.

### 4.7 Completion on a symbol's `:`

Typing `:` where a symbol literal starts in an `.xdl` file opens the completion at once, as typing a
letter does. The values that a symbol slot takes, such as a class in a `ClassRef` slot or the
members of a symbol set, then show
before any name is typed. A `:` starts a symbol after a blank, at the start of a line, or after `[`,
`,` or `(`. After a name or a string, it ends the key of a map entry (`key:`, `"k":`) and opens
nothing.

- The IDE decides, not the server. The `SymbolAutoPopup` of the plugin, a `TypedHandlerDelegate`,
  schedules the auto-popup of the platform. The auto-popup runs the completion of LSP4IJ, as for a
  letter. The server does not list `:` among its trigger characters. A trigger character applies to
  every client and to every `:`, the `:` of a map entry included, and the capabilities of the server
  cannot express which `:` opens the completion.
- What shows: the server reads a bare `:` as a symbol literal (§4.6), so all the members of a symbol
  set show with nothing typed. At a `ClassRef` slot, the marker of the server brings the classes of
  the slot. With nothing typed, these are all the inheritors of its supertype. At a slot with no
  supertype, nothing shows until a name is typed (§4.9). At a position with no items, no popup opens.
- Tests: `SymbolAutoPopupTest` asserts which `:` starts a symbol. The popup is checked by hand.

### 4.8 The IDE's line width

Two features write `.xdl` text for the user. Both lay lines out to the IDE's right margin, the code
style's `getRightMargin` for the file's language (`LineWidth`), so that neither writes a line that the
editor's guide marks as too long:

- **Reformat Code.** LSP's `FormattingOptions` carry the tab size and `insertSpaces`, and admit extra
  properties. `XdlFormattingFeature` adds the margin as `xdl.lineWidth`, and the server's formatter
  takes it as its width (`XdlTextDocumentService.LINE_WIDTH_OPTION`; the canonical 100 when a client
  sends none). Range formatting is not offered. `LanguageServerSpec` tests the server's side.
- **The Visual editor's edits.** `EditPlanClient` sends the margin as the op's `lineWidth`
  (`visual-editor-edits.md` §3). When an item is added to a one-line container and the line would
  pass the margin, the planner wraps the container, one item per line.

### 4.9 Class names in a `ClassRef` slot

The Gradle bootstrap declares `type ClassRef = Symbol`, a JVM class by its fully-qualified name as
written in Java source, such as `:com.example.GreetingPlugin`. Two aliases of it name a class of a
known kind: `PluginClassRef` (a top-level `org.gradle.api.Plugin`) and `ReactionClassRef` (an
`org.gradle.api.xdl.Reaction`). A plugin descriptor's `implementationClass` and `reactions` have these
types. Completion in such a slot offers the classes of the IDE's index and writes the name of the chosen
class.

- **The server marks the slot, and the IDE gives the classes.** A server has no class information,
  since the multiverse manifest carries schemas and not classpaths. The IDE indexes every Java, Kotlin
  and Groovy class of the project and its libraries. The server therefore marks the position, and the
  plugin fills it.
- **Only a server with the Gradle extension marks the slot.** The marking is in the server
  extension of the Gradle integration (`GradleServerExtension` of gradle/gradle's `xdl-lsp-extension`). A Gradle distribution with XDL
  support carries it in the classpath of its `tools/bin/xdl-lsp`, and the plugin starts that server
  where the project's Gradle has one (§4.2). The server that the plugin bundles lacks the extension:
  with it, a slot offers no class, and the plugin says so once (§4.13). The extension announces the
  marking and the class fields of the model as the feature `classRef`, and the plugin reads a marker
  and a class field only while the server announces it at the version of the plugin. The marking uses the
  generic completion hook of the extension point, `ServerExtension.completeValue`. The server calls it at
  a value position of a `.xdl` with the property, the type at the cursor and the symbol literal typed so
  far. These are read from the slot that the server's items come from (`Completions.valueSlotAt`). The
  regular `xdl-lsp` package neither marks a slot nor knows which class a slot takes. Its own code about
  `ClassRef`, such as the check of a class name (`PluginAuthoring.classRefProblems`), finds the two
  slots of a plugin descriptor by their property names.
- **The slot is recognized from its declared type.** A transparent alias leaves no trace in the
  resolved type. The extension (`ClassRefs.of`) therefore reads the type that the property is declared
  with, and resolves it in the scope of the declaring schema. The type is `ClassRef` or `[ClassRef]`,
  directly or through further transparent aliases, resolving to `xdl.gradle.bootstrap.ClassRef`. The
  code does not meet this rule today. It marks a list of lists of `ClassRef` as a slot when two aliases
  or more stand between the two lists, as `[M]` with `type M = L` and `type L = [ClassRef]` (the `TODO`
  at `ClassRefs.classRefOf`). The class that the slot takes is read from the same chain. The first of the
  bootstrap's `PluginClassRef` and `ReactionClassRef` that the chain passes names the supertype, and
  `PluginClassRef` takes only top-level classes. A chain that passes neither takes any class. The name
  of a property has no effect, and the `ClassRef` of another package is a different type.
- **The marker** (`ClassRefs.marker`). At such a slot, the server appends one completion item,
  `JVM class`. Its `data` is `{"xdl.classRef": {"supertype": "<fqn>", "nested": false}}`, and each
  field is present only when it differs from its default. When the cursor is in a symbol literal, its
  text edit covers that literal from its `:` to the cursor, a bare `:` included
  (`implementationClass :|`). The server sends it only to a client that asks with the initialization
  option `classRefCompletion` (`GradleServerExtension.completeValue`). Only the plugin sets the option
  (`XdlSettingsContributor`), and `XdlServerConnectionProvider.withDefaults` merges it into options
  saved before. Another client of a server with the extension therefore does not get an item that it
  cannot use.
- **What may go in the slot** is a fact of the Gradle integration. The extension holds it (`KINDS` in
  `ClassRefs`), and not the regular server or the plugin. The marker carries it, so the plugin names no
  Gradle type. `implementationClass` takes a top-level class that extends `org.gradle.api.Plugin`,
  since it is loaded with `Class.forName` from that spelling. Each `reactions` element takes a class
  that implements `org.gradle.api.xdl.Reaction`, nested ones included, since javac resolves
  `@BindReaction(<name>.class)`. Any other `ClassRef` slot takes any class. The doc comments of
  `ClassRef`, `PluginClassRef` and `ReactionClassRef` in the bootstrap (`settings-bootstrap.xdls` in
  `xdl-runtime`) state these classes for a plugin author.
- **The plugin side.** `XdlLanguageServerFactory.createClientFeatures` installs `XdlCompletionFeature`,
  an `LSPCompletionFeature` that drops the marker and adds the classes of the slot in its place
  (`ClassRefCompletion`). Every other item goes through LSP4IJ unchanged. Each class shows its simple
  name, with its package beside it and its icon. It matches by simple name, and by qualified name when
  a dot is typed, camel humps included (the platform's `CamelHumpMatcher`). It replaces the symbol typed
  so far with `:` and its qualified name, as §4.6 describes. Without the marker's edit, the symbol typed
  before the cursor is read from the text, with its `:` when it has one. For example, `implementationClass Gre|`
  gets its `:`, and `:|` does not double it. At most 200 classes join one completion, the best matches:
  a real prefix before a camel-hump match, and the project's classes before a library's. With more
  matches, or with nothing typed, the completion runs again at the next keystroke.
- **Where the classes come from:** the `org.xdl.ide.classRefLookup` extension point. Its only
  implementation, `JavaClassRefLookup`, reads the index of the Java plugin. The plugin depends on
  `com.intellij.java` optionally (`<depends optional="true" config-file="xdl-java.xml">`), and only the
  classes that `xdl-java.xml` registers use it (`JavaPluginIsolationTest` checks the imports). In an IDE
  without the Java plugin, the plugin still loads, a `ClassRef` slot offers no classes, and its
  field in the Visual editor is a plain text field.
- **Which classes:** when the project has the supertype, the slot offers its inheritors
  (`ClassInheritorsSearch`, abstract ones included). A slot without a supertype, or whose supertype the
  project does not have (no Gradle API on the classpath), offers the classes whose name matches what is
  typed (`PsiShortNamesCache`), or the classes of the package that a dotted prefix names. With nothing
  typed and no supertype, the slot offers no class, since a list of every class is not a suggestion.
  These are not offered: anonymous and local classes, type parameters, names with `$`, and nested
  classes where the slot takes only top-level ones. Nothing is offered while the IDE is indexing.
- **Tests:** `ClassRefSpec` (gradle/gradle's `xdl-lsp-extension`) checks the recognition and the marker, with the option
  gate, and `GradleServerExtensionSpec` there the feature that the extension announces. `ServerExtensionSpec` (`:xdl-lsp`) checks the hook. `ClassRefLookupTest` (plugin, a light Java
  fixture) checks the lookup and the reading of the marker. `ClassRefInsertTest` (plugin) checks what
  accepting a class writes, with the marker replayed by a test contributor. The completion popup inside
  a running IDE is checked by hand.

### 4.10 Line comments

The platform's *Comment with Line Comment* and its comment continuation on Enter require a
commenter or comment tokens of the file's language, and the platform reads these files as plain
text. The plugin adds an action of its own on the same shortcut. The server continues a comment on
Enter, in its answer to the on-type formatting request of §4.5. The rules are in
`editor-line-comments.md`.

### 4.11 File types and icons

`.xdl` and `.xdls` are file types of their own (`XdlFileType`, `XdlsFileType`), for the name and
icon the IDE shows. They are not language file types, so the platform still gives the files
plain-text PSI. LSP4IJ's semantic tokens check that the PSI language is `TEXT`, and its mappings
are by file-name pattern, so the file types change neither. A file type of its own does not get
some parts of plain text, and the plugin registers them for both file types:

- the lexer of plain text (`XdlPlainTextHighlighter`, which colors nothing);
- the brace matcher of plain text (`XdlBraceMatcher`), with which Enter closes an unmatched `{`;
- the word and TODO indexers.

The icons are in `resources/icons/xdl/files`, each with a `_dark` variant. `docs/brand/icons.py`
generates them, and `docs/brand/README.md` describes the design. The icon is two stacked planes,
the upper plane hiding the lower one, crossed by an X. The X has the Gradle Gradient of the brand
guidelines (https://develocity.ai/brand), `#209BC4` to `#4DC9C0` from top left to bottom right. The
edges and fills are flat, mixed for the background of the theme.

- `xdl` is that icon.
- `xdls` has only the edges of the planes, and gradient verticals between their side corners.
- `gradleXdl` is the Gradle elephant behind a small `xdl`, as the script icon of the Kotlin DSL
  has it.

A `*.gradle.xdl` script gets `gradleXdl` through a `FileIconProvider`. The elephant and its cut-out
are those of `kotlinGradleScript.svg` in the Kotlin plugin. They are used under its Apache 2.0
license, and the generated file keeps its copyright notice.

An association of `*.xdl` with another file type that a user makes in
Settings | Editor | File Types takes precedence over the plugin's.

### 4.12 The Visual tab

Status: built. An `.xdl` configuration file opens in one composite editor of the text and the Visual
editor, in three layouts that the editor's toolbar switches: Text, Text and Visual Editor, and Visual
Editor (`docs/specs/visual-editor-ux.md` §2). A schema, and a read-only effective view that the
server generates (`*.effective.xdl`), keep the plain text editor
(`XdlVisualEditorProvider.isVisualEditable`). The Visual editor shows the document as a tree of its
root's properties, extensions, rules and presets. Each row shows its value, its state and where the
value comes from, with controls that edit the file in place. The Visual editor is a view and an
editor over the same document:

- Every edit is a text edit that the server plans (`xdl.planEdit`). The plugin applies it through the
  IDE's document, as one undo step.
- Every change to the text rebuilds the tree from the server's model (`xdl.editorModel`). The change
  can be typed, undone, or made by a plugin.

The text and the Visual editor disagree for at most one round trip. Three specs define the tab:

- `visual-editor-model.md`: the model that the server serves (nodes, states, controls, sources, rules
  and presets), and the `xdl/editorModelChanged` notification on which the tab asks for the model
  again.
- `visual-editor-edits.md`: the planner. It gives the operations, the text each writes, the placement
  and shape rules, the post-edit check, the refusals, and the container, rule-body and preset cases.
- `visual-editor-ux.md`: the tab itself. It gives the layout, the rows and value controls, the
  keyboard and focus, the previews of lossy edits, the open questions, and what is not built.

How the plugin carries the tab:

- **The server side is an extension.** The regular `xdl-lsp` image carries the planner's
  commands (`:xdl-lsp-planner`), and no other editor code. The plugin's `lib/server/` adds
  `:xdl-lsp-editor`, a `ServerExtension` that the server finds on its classpath (`META-INF/services`),
  and the server of a Gradle distribution with XDL support carries it too (§4.2). It registers the
  notification and its initialization option. The `ClassRef` completion belongs to
  the Gradle extension (§4.9), and so do the class fields of the editor model, which share its reading
  of a slot. The tab needs the feature of the planner, `editPlanner`, and its live refresh the feature
  of `:xdl-lsp-editor`, `editorModelChanged` (§4.13). The planner runs the `:xdl-editor-model` and `:xdl-editor-core` modules,
  which are portable. The browser playground runs
  the same model and planner in-process (`visual-editor-ux.md` §9).
- **The tab is Compose over Jewel** (`editors/intellij/plugin`, `org.xdl.ide.visual`). It holds:
  - the tree view;
  - the field drafts, with their keystroke filters and their commit pause;
  - the pending rows for new items;
  - the edit flow, which keeps a sent value shown until a model has it;
  - the previews, find, and the timing trace (`visual-editor-ux.md` §12).

  Its pure logic (rows, actions, drafts, the edit flow, key actions) is tested without an IDE. The
  Compose rows themselves are not tested (`visual-editor-ux.md` §9a).
- **Actions.** *Go to Declaration* navigates from the selected row as the text editor's action does
  at that row's name. It runs from the platform's shortcut and the Navigate menu while the tab has the
  focus (`visual-editor-ux.md` §3a). Delete, Backspace and Enter act on the focused row (§3a). Undo
  and redo are the document's, from the tab's toolbar and from the platform's keys. *Jump to Source*
  opens the text tab at the row's range.
- **Settings.** The tab uses the IDE's right margin as the planner's line width (§4.8).
  It keeps its own toggles (code names, documentation) in `VisualSettings`, not in the server's
  options.

### 4.13 The features of the server

The server announces the features of its extensions in its answer to `initialize`, each with a
version (`language-server.md` §7). The plugin can start a server of another build than its own, the
server of the project's Gradle or the program of the setting (§4.2), so it gates each feature that
it uses on the announcement, and requires the version that it speaks.

- **The reading.** LSP4IJ 0.21.0 calls `LSPClientFeatures.setServerCapabilities` with the
  capabilities of the answer to `initialize`, before it sends `initialized` (`LanguageServerWrapper`
  in LSP4IJ). The plugin's client features, `XdlClientFeatures`, record the announcement in the
  project's `XdlServerState`, beside the server that `XdlServerConnectionProvider` started, which the
  discovery's `Choice` gives (§4.2). The Visual tab reads the capabilities of the server that it asks
  (`LanguageServerItem.getServerCapabilities`). `XdlServerFeatures` reads the announcement, and holds
  the gates and their messages. A server that announces nothing under `xdl` serves none of the
  features.
- **The versions.** The plugin speaks the versions of `editPlanner` and `editorModelChanged` of the
  `:xdl-editor-model` that it bundles (`EditorFeatures`), and mirrors the name and the version of
  `classRef` (`XdlServerFeatures.CLASS_REF`) and the two keys of the announcement
  (`XdlServerFeatures.ANNOUNCEMENT_KEY` and `FEATURES_KEY`). A version other than the plugin's,
  older or newer, fails the gate as an absent feature does, and so does an entry that is no version
  (`language-server.md` §7.4).

| Feature | What needs it | When the server does not serve it |
|---|---|---|
| `editPlanner` | the Visual tab | the tab shows the message below in place of the tree, sends no command, and does not retry; a change of its document reads the announcement again |
| `classRef` | the class names of a `ClassRef` slot in the text (§4.9), and the class fields of the Visual tab (`visual-editor-model.md` §5.1) | no class names, as with a server without the Gradle extension: the plugin drops a marker, and drops the `classRef` of every control of a model (`withoutClassFields`); and a balloon with the message, once while the project is open |
| `editorModelChanged` | the refresh of the Visual tab after a change to another file (`visual-editor-model.md` §12) | the tab refreshes on the changes of its own document only, and the message is one line of `idea.log` |

The message of a gate that fails says which server runs and what to do. It is a sentence on the
server and the feature, and the advice after it. The server is named from the discovery's `Choice`:

- the program of the setting: `The XDL language server <program>`;
- the server of a Gradle home or of a wrapper: `The XDL language server of Gradle <version>`, or
  `The XDL language server of the Gradle at <home>` when the plugin cannot read the version;
- the bundled server: `The XDL language server that the plugin bundles`.

The sentence is `<server> does not serve <feature>.` for an absent feature, `<server> serves
<feature> in version <n>, and this plugin reads version <m>.` for another version, and `<server>
announces <feature> with the version <value>, which is not a version that this plugin reads.` for an
entry that is no version, with the entry as the server sent it. The feature is
`the Visual editor`, `class-name completion in a ClassRef value`, or `the refresh of the Visual
editor after a change to another file`. The advice:

- for a newer version, whatever the server: `Update the XDL plugin.`;
- for the server of a Gradle: `A newer Gradle with XDL support serves it.`, and `Use a Gradle with
  XDL support that serves version <m> of it.` for an entry that is no version;
- for the program of the setting: `Name a server that serves it under Settings | Advanced Settings |
  XDL | Language server program, or clear the setting to use the server of the project's Gradle.`;
- for the bundled server, `The server of a Gradle distribution with XDL support serves it.` for
  `classRef`, which it never serves, and `Reinstall the XDL plugin from a complete distribution zip.`
  for the two others, which it always serves.

For `classRef`, the bundled server that the plugin starts because the project's Gradle has no XDL
tools gives the notice of §4.2: `The Gradle of this project has no XDL tools, so the plugin runs the
language server that it bundles. That server does not serve class-name completion in a ClassRef
value. The server of a Gradle distribution with XDL support serves it.` For the bundled server of a
project whose Gradle the plugin did not ask, with no Gradle build, not trusted, or with a wrapper
that failed, the gate of `classRef` writes its message in `idea.log` and shows no balloon.

The plugin reads the version of a Gradle home from the `versionNumber` of
`org/gradle/build-receipt.properties` in its `lib/gradle-base-services-<version>.jar`, the receipt
from which Gradle reads its own version. The name of the home and the `distributionUrl` do not give
it for a distribution that the build names by a path. The plugin cannot know the first Gradle version
that serves a feature, since gradle/gradle decides it with each release, so the advice names none.

Each gate that fails reports its message once while the project is open (`XdlServerState`), and the
plugin writes the announcement of each server it starts in `idea.log`, on a line that starts with
`xdl-lsp features:`. `XdlServerFeaturesTest` checks the reading, the gates and the message of each
gate for each server, `ClassFieldsGateTest` the dropped class fields, and `XdlPluginRegistrationTest`
that the bundled server announces `editPlanner` and `editorModelChanged` at the versions of the
plugin, and no `classRef`.

## 5. Alternatives considered

- **JetBrains' built-in LSP API (`com.intellij.modules.lsp`).** Not available in IntelliJ IDEA
  Community per the platform docs; its entry points were deprecated and renamed in 2026.1.4
  (`LspServerSupportProvider` → `LspIntegrationProvider`). LSP4IJ is the only route covering
  both editions.
- **An LSP4IJ user-defined-server root.** Roots are zip descriptors
  (`root.json`, `initializationOptions.json`, `installer.json`) contributed by pull request
  to the LSP4IJ repo — no plugin extension point — and still leave the binary install to the
  user. Not a substitute for a plugin.
- **A native XDL language plugin** (own lexer/PSI). Explicitly out of scope; the server is the
  single source of language intelligence across editors.

## 6. Blockers and risks (none hard)

- **LSP4IJ cannot be pinned to a version.** IntelliJ has no version range for a dependency on a
  plugin that it does not bundle, so Marketplace installs the latest LSP4IJ. Liberty Tools documents
  this and keeps a table of tested versions. The XDL plugin keeps no such table.
  `editors/intellij/README.md` states the plugin's floor and the versions of IntelliJ IDEA and LSP4IJ
  that CI builds against. The plugin uses LSP4IJ's documented API: `fileNamePatternMapping`,
  `ProcessStreamConnectionProvider`, `JavaProcessCommandBuilder`, `CommandExecutor` and the settings
  contributors.
- **The plugin's classpath.** The server's jars stay out of `lib/` itself (§4.2). The build puts
  them under `lib/server/`, and the plugin never declares LSP4J as a compile dependency.
- **Toolchain.** IntelliJ IDEA 2026.2 is compiled for Java 25 and runs on it, so the plugin build's
  toolchain is 25, for javac and the Kotlin compiler (`kotlin { jvmToolchain(25) }`). The included
  root build stays on 17. Neither build has a resolver that downloads a toolchain, and CI's
  `setup-java` provides both. A machine therefore needs JDK 17 and 25 installed, or the foojay
  resolver added to the plugin's `settings.gradle.kts`.
- **Kotlin.** The editor features are Kotlin, which the Kotlin Gradle plugin compiles against the
  stdlib that the platform bundles. The plugin ships no stdlib
  (`kotlin.stdlib.default.dependency=false`), since a second stdlib on the plugin's classloader would
  clash with the IDE's. The wiring of LSP4IJ stays Java (§4.1).
- **The cost for the root build.** `./gradlew build` and `./gradlew test` of the root build never
  see the plugin, which is built only on request (`./gradlew -p editors/intellij/plugin …`). The cost
  goes the other way only: a run of the plugin build configures the included root build, the
  direction that the dependency on the server needs.
- **The first build downloads IntelliJ IDEA 2026.2.3** (about 1 GB) into the Gradle cache, once for
  each machine or CI runner.
- **Isolated projects and the configuration cache.** The plugin build passes with both on (§4.1).
- **The gradle/gradle composite and dependency verification.** A build of gradle/gradle with
  `--include-build` includes the root build, and gradle/gradle enforces strict dependency
  verification. When the plugin was a subproject
  of the root build (§4.1), configuring it there put the buildscript classpath of the IntelliJ
  Platform Gradle Plugin under that verification. Three artifacts had no checksum in gradle/gradle's
  `verification-metadata.xml`: `intellij-platform-gradle-plugin-2.19.0`, `dd-plist-1.30` and
  `undertow-core-2.4.3.Final`. That was the whole cost at configuration time. An init script that
  reported every configuration resolved by the plugin project's `help` saw nothing beyond `buildSrc`'s
  own configurations, and the IDE and LSP4IJ are resolved only when the plugin's tasks run. Since
  the plugin build is standalone, the gradle/gradle composite has no IntelliJ Platform Gradle Plugin
  on any classpath, and gradle/gradle's verification needs no entry for these artifacts.
- **The version compiled against.** The plugin compiles against IntelliJ IDEA 2026.2.3 and LSP4IJ
  0.21.0, the versions of its catalog, and users run that IDE or a later one. `verifyPlugin` checks
  the binary compatibility of the plugin with the recommended set of IDEs, the newest included.
  Only compatibility problems and an invalid plugin fail it (the `Deliberate:` at `failureLevel`
  in `editors/intellij/plugin/build.gradle.kts`).
  Only the release workflow, `release-intellij-plugin.yml`, runs it, and neither the jobs of
  `test.yml` nor `check` do. The `Deliberate:` at `pluginVerification` in
  `editors/intellij/plugin/build.gradle.kts` gives the reason for `check`.
- **Type Hierarchy (`Ctrl-H`) does nothing on IntelliJ IDEA Ultimate and from 2026.1.4 on.** The
  cause is LSP4IJ's (redhat-developer/lsp4ij#1661), and the plugin does not change it.
  `editors/intellij/README.md` gives the workaround.
- **Distribution.** The plugin is self-published (§1). CI's `intellij-plugin` job runs the plugin's tests, a few of
  them in a headless IDE, builds the zip, and attaches it to the run as the workflow artifact
  `xdl-intellij-plugin`. The workflow `release-intellij-plugin.yml` builds the zip of a release and
  attaches it to a draft GitHub release, which a maintainer publishes
  (`contributing/releasing-editors.md`). Users install it under Settings | Plugins, with Install
  Plugin from Disk of the gear menu. A Marketplace listing would add a vendor URL and email, a 40×40
  `META-INF/pluginIcon.svg`, change notes, signing and `publishPlugin`, each a line of the IntelliJ
  Platform Gradle Plugin's DSL. IntelliJ installs LSP4IJ for a plugin installed from disk.
  `PluginInstaller.installFromDisk` runs `PluginInstallOperation.checkMissingDependencies`, which
  looks the missing plugin up on Marketplace and asks whether to install it. This was seen with a
  build of the plugin whose since-build was 242, on IntelliJ IDEA Community 2024.2.6, and has not
  been checked on 2026.2. `editors/intellij/README.md` describes the flow.
- **CI.** The root `test` job runs `./gradlew check`, which does not reach the plugin's build, so it
  needs no exclusion and stays on JDK 17 with no IDE download. The `intellij-plugin` job of
  `.github/workflows/test.yml` runs `./gradlew -p editors/intellij/plugin test buildPlugin
  verifyPluginStructure`. It sets up JDK 25 and 17 and hands both to Gradle through
  `-Porg.gradle.java.installations.fromEnv`, since neither build has a resolver that downloads a
  toolchain. Locally, the plugin's tests run only when its build is run.

## 7. The build

The build at `editors/intellij/plugin/`, its tasks, its layout and how to try the plugin in a
sandbox IDE are in `editors/intellij/plugin/README.md`.

Before a Marketplace listing, the plugin needs a `semanticTokensColorsProvider` tuned to the
server's token legend, keymap defaults for the two command actions, a
`LanguageServerEnablementSupport` and signing. The release workflow already runs `verifyPlugin`
against the recommended IDEs, the newest included.

## 8. Sources

- LSP4IJ: `docs/DeveloperGuide.md`, `docs/LSPApi.md`, `docs/UserDefinedLanguageServer.md`,
  `docs/UserDefinedLanguageServerRoot.md`; sources `StreamConnectionProvider`,
  `JavaProcessCommandBuilder`, `LanguageServersRegistry`, `LanguageServerSettings`,
  `LanguageServerFactory`, `LSPCommandContext`, `CommandExecutor`
  (https://github.com/redhat-developer/lsp4ij, `main`).
- Marketplace: LSP4IJ 0.21.0, since-build 242, no until-build
  (https://plugins.jetbrains.com/plugin/23257-lsp4ij).
- Quarkus Tools `QuarkusServer.java` and `build.gradle.kts`
  (https://github.com/redhat-developer/intellij-quarkus).
- Liberty Tools user guide, "LSP4IJ is automatically installed…"
  (https://github.com/OpenLiberty/liberty-tools-intellij/blob/main/docs/user-guide.md).
- IntelliJ Platform docs: Plugin Dependencies; Language Server Protocol (built-in API
  availability); IntelliJ Platform Gradle Plugin 2.19.0 dependencies extension and tasks.
