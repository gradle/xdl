# Agent integration of the IntelliJ plugin (spec)

Status: phase 1 of §9 is implemented in `editors/intellij/plugin`, which is §1 to §5 without the
design of §5.4. The skills of §6 and the MCP tools of §7 are a proposal, with no code in this
repository. §10 lists what the code of phase 1 leaves out, and what is not verified.

This document specifies what the IntelliJ plugin (`editors/intellij/plugin`) gives to a coding agent
that works in a project the IDE has open. The agent can run in the IDE terminal (Claude Code, Codex
CLI, Junie CLI) or in the IDE's agent chat (Air, Junie, Claude Agent). The aim is that the agent
finds the XDL tools, the skills and a current sync manifest with no setup by the user.

## 1. The rule

The plugin bundles no tool and no Gradle skill for agents. It takes them from the Gradle
distribution of the project, which ships them in the `tools` directory of its Gradle home:

- `tools/bin` holds `xdl-lsp`, `xdl-lsp-client`, `xdl-fmt` and `xdl-gradle-sync`;
- `tools/skills` holds a Claude Code marketplace, `xdl-gradle`, with the plugins `xdl-gradle-lang`
  and `xdl-lang`. A skill is at `tools/skills/<plugin>/skills/<skill>/SKILL.md`.

The server, the tools of the agent and the skills then come from one distribution, and their
formats agree (`docs/specs/server-discovery.md` §2).

### 1.1 The tools directory of a project

The tools directory of a project is the `tools` directory of the Gradle home that
`XdlServerDiscovery` found for the running server (`Choice.gradleHome`,
`docs/specs/intellij-lsp4ij-plugin.md` §4.2). When the source of the server is the setting or the
bundled server, the tools directory is the `tools` of the first linked build's Gradle home that
holds a server. The setting chooses the server only, and the other tools stay those of the build's
Gradle. A project that is not trusted has no tools directory.

### 1.2 A distribution that the wrapper installed

The wrapper sets the executable permission of `bin/gradle` only (`Install.setExecutablePermissions`
in gradle/gradle). On macOS and Linux, the start scripts in `tools/bin` of a distribution that the
wrapper installed are then not executable. `GradleToolsQuery.isProgram` reads such a script as no
program, so the plugin starts the bundled server and shows the balloon for a Gradle with no XDL
tools. A shell cannot start the script by its name either.

This was seen on 2026-12-02 with a distribution of the branch `bamboo/xdl-integration/i`. Each
feature of this document needs a fix of it. The fix is in gradle/gradle (gradle/gradle#40076): the
wrapper sets the permission of each start script in `tools/bin`, and `--print-tools-path` sets it
too, for a distribution that an older wrapper installed. The wrapper code of a build is that of its
`gradle-wrapper.jar`, or of the IDE's Tooling API, and not that of the distribution, so the second
part is the one that reaches most builds.

For the same reason, the discovery does one more step. When the Gradle home of a linked build holds
a start script of the server that is not executable, the discovery asks the wrapper of that build,
whose `--print-tools-path` sets the permission (`XdlServerDiscovery.choose`). It takes the answer
only when the wrapper names that same Gradle home. A wrapper of another Gradle than the one the IDE
uses for the build leaves the scripts as they are, and the build then counts as one with no tools.

### 1.3 The service

The plugin keeps the tools directory of each project in a project service (`XdlTools`). Each
feature of this document reads the service, and runs no discovery of its own. The service takes
its value from a discovery: at a start of the server, and after a Gradle sync (§3).

Before the first discovery, the service runs none, since a discovery can run a wrapper and block.
The tools directory is then also the `tools` of the first linked build's Gradle home that holds a
server (§1.1). A terminal that opens before an XDL file then has its environment (§4).

The linked builds of a project can have different Gradle versions. A run for one build (§5) takes
the tools directory of that build's own Gradle home (`XdlTools.toolsDirOf`), and a build whose
Gradle home has no `xdl-gradle-sync` gets no run.

## 2. The states of a project

| State | Server | Tools directory | Sync manifest |
|---|---|---|---|
| Not trusted | bundled | none | not written by the plugin |
| Trusted, no Gradle build | bundled | none | not applicable |
| Trusted, no Gradle with XDL tools | bundled, with the balloon of `intellij-lsp4ij-plugin.md` §4.2 | none | not written by the plugin |
| Trusted, before the first Gradle sync | of the wrapper's answer, or bundled | of the wrapper's answer, or of a linked build's Gradle home (§1.1), or none | absent or old |
| Trusted, after a Gradle sync | of the linked build's Gradle home | of that Gradle home | current (§5) |
| Trusted, with the server setting | of the setting | of a linked build's Gradle home (§1.1), or none | as without the setting |

In a state with no tools directory, the plugin sets no terminal environment (§4), runs no sync (§5)
and gives only the base skill (§6).

## 3. After a Gradle sync

Today the choice of the server holds until the next start of the server. A Gradle sync that
downloads the distribution, or that follows a change of the Gradle version, does not change it.

When a Gradle sync of a linked build ends, with success or with a failure, the plugin does these
steps in this order. A failed Gradle sync gets them too, since it can fail for the very reason
that the schemas are old: an XDL file of the build is then wrong by the schemas that the server
still reads. A cancelled Gradle sync gets none.

1. It runs the discovery again, also when the server did not start yet, so that the sync, the
   terminal and the skills have the tools directory. The Gradle home is known now, so the discovery
   runs a wrapper only for the distribution of §1.2.
2. When the new choice has a Gradle home, it sets the tools directory of the project to the
   `tools` of that home. Any other choice, which a wrapper that fails also gives, leaves the tools
   directory as it is. When the new choice is a program other than the
   program of the server, and the server is started or starting, it restarts the server
   (`LanguageServerManager.start` with `forceRestart`).
3. It runs the sync of §5.

The plugin does not restart the server when the program is the same. A restart drops the warm
state of the server, and the Visual editor then loads its model again. It does not start a server
that the user stopped or disabled. It does not replace a running server by the bundled one, which
the discovery also gives when a wrapper fails.

The plugin listens for the end of a sync in `xdl-gradle.xml`, which the platform loads only where
the Gradle plugin is installed. The listener is an `ExternalSystemTaskNotificationListener`
(`XdlGradleSyncListener`), which takes the success and the failure of a task of the type `RESOLVE_PROJECT`
of the Gradle system.

## 4. The terminal environment

The plugin registers a `shellExecOptionsCustomizer` of the Terminal plugin, in a configuration file
with an optional dependency on that plugin. For each new shell session of a project that has a
tools directory, the customizer does two things:

- It appends `<tools>/bin` to `PATH` (`appendEntryToPATH`).
- It sets `XDL_TOOLS_DIR` to the tools directory.

The entry goes at the end of `PATH`, so that a tool the user installed comes first. This agrees
with the override of `docs/specs/server-discovery.md` §1.

The base skill finds `xdl-lsp-client` with `command -v`, so it needs no change for this. The client
starts the `xdl-lsp` beside it, so the server of a validation is the server of the distribution.

A shell session that started before the tools directory changed keeps its environment. The plugin
does not change a running session.

The customizer sets no `JAVA_HOME`. The start scripts of the tools then take the Java of the user's
shell. §10 records the question.

## 5. The sync manifest

The server resolves a `.gradle.xdl` file from the manifest that `xdl-gradle-sync` writes
(`docs/specs/multiverse-manifest.md`). The plugin runs that program so that the user and the agent
do not need to.

### 5.1 The run

The plugin starts `<tools>/bin/xdl-gradle-sync sync <root> --gradle-installation <gradleHome>` for
the root of a linked build, as a process apart from the IDE. §5.2 says for which builds. `JAVA_HOME` is the Gradle JVM of
the build, so that the run joins the daemon of the IDE's sync, and the IDE's runtime when the IDE
gives none. The run is a background task with a progress indicator, and its cancel stops the
process.

The plugin does not load the program in the IDE's process. The program holds a Tooling API client,
which must not share a classpath with the client of the IDE's Gradle plugin.

When the run ends with success, the plugin does nothing more. The `ManifestWatcher` of the server
loads the new manifest. When the run fails, a balloon of the `XDL` notification group shows the
last line of its output, with an action that opens the full output.

### 5.2 When the plugin runs it

- After each Gradle sync that ends with success or with a failure (§3), for the build of that sync.
- When the user starts the action **Sync Schemas** of the Tools | XDL menu, for each linked build.
  The action saves the open documents first, as a Gradle sync of the IDE does, since the run reads
  the disk. This run shows a balloon at a success too.
- When the server reports a stale sync and the setting of §5.5 is on, for the build of the report.
- When a `<plugin-id>.xdl` plugin descriptor of the project is saved. Its defaults are a snapshot
  in the manifest, and a Gradle sync does not follow from the change. The plugin does not do this
  yet (§10).

One run is active for each root at a time. A request during a run starts one more run after it
ends, and further requests in that time join that one. The run that follows reads the tools
directory again, and shows the balloon of a success when a request of the user joined it. A run
that the user cancels shows no balloon.

### 5.3 A sync that the server reports as stale

A change of `pluginManagement`, `plugins` or `include` in `settings.gradle.xdl` needs a Gradle sync
first, and then the run of §5.1. The server knows which edits make the manifest stale, and the
plugin follows its report. It does not make the IDE watch files of its own choice.

The plugin sets the initialization option `syncMayBeStale`, and the server then sends the
notification `xdl/syncMayBeStale` in place of its warning (`docs/specs/language-server.md` §8). For
the notification, the IDE shows its icon that loads the changes of a build, as it does after an
edit of a `settings.gradle.kts`, and the plugin shows no message (`XdlStaleSync`). When the user
takes the offer, the plugin starts the Gradle sync of the build, which ends with the run of §5.1. A
Gradle sync that the user starts another way withdraws the offer too.

A server that does not know the option still sends its warning, and the IDE then shows the warning
and makes no offer. The server of a Gradle distribution that is older than the option is such a
server.

The offer is an entry of the plugin in the reload tracker of the IDE (`XdlSchemasReload`, with
`ExternalSystemProjectTracker` and `ExternalSystemProjectAware`), one for each linked build that
the server reported:

- The entry has no settings files. The plugin marks it as changed at a report (`markDirty`, then
  `scheduleChangeProcessing`).
- The entry turns the automatic reload off for itself (`isDisabledAutoReload`), so the IDE always
  shows the icon and never starts the sync by itself. The server reports each edit, and an
  automatic sync would then follow each keystroke.
- The entry is of a system of its own, `XDL`, since the Gradle plugin owns the entry of the build
  in the system of Gradle. The IDE names the system in the offer.

These are public classes of the platform. The Gradle plugin has an extension point that makes the
IDE watch more files as build scripts (`autoReloadSettingsCollector`), which the plugin does not
use: its interface is internal to the platform, and it would watch files that the plugin picks,
where the server knows the edits that matter.

The plugin shows the warning of the notification, and makes no offer, in each of these cases:

- the notification names no path, as for the plugins whose `plugins` list changed, or a path that
  no linked build holds;
- the plugin has no `xdl-gradle-sync` for that build, so the Gradle sync would not end with a run.

The plugin does not read the warning of a server older than the notification, which the IDE then
shows as a balloon. The server reports each edit and each save of a settings file, and the plugin
marks its entry at each report. So the icon shows again for an edit that comes after a Gradle sync
withdrew it. The plugin shows the warning for the first report of a manifest only (`first`).

### 5.4 The second design

A later version can fetch the universes inside the IDE's own Gradle sync, and save the second
Gradle invocation. A `GradleProjectResolverExtension` gives a `ProjectImportModelProvider` that
does the work of the build action of `xdl-gradle-sync`, and the plugin writes the manifest when the
models arrive. The distribution registers the model builders itself, so the plugin adds nothing to
the classpath of the daemon. This design needs the model interfaces and the manifest writer in the
plugin, at the version of each distribution, which the design of §5.1 does not.

### 5.5 The automatic sync

The setting **Sync schemas automatically**, on the page Settings | Languages & Frameworks | XDL
and off by default (`XdlSettings`), replaces the offer of §5.3 with a run of §5.1. It is one value
for every project, as the setting of the server program is.

With the setting on, the plugin makes no offer for a report. It follows the reports of the server,
and watches no file itself (`XdlAutoSync`):

- A report of a change that is on disk (`onDisk`, `docs/specs/language-server.md` §8) requests a
  run of `xdl-gradle-sync` for the build of the report. The server sends one for each save of a
  settings file, also while a run is active, and that request starts one more run after the active
  one (§5.2).
- A report of an edit that is not on disk starts no run, since a run reads the disk. The plugin
  saves the edited document one second after the last such report for it (`changedInEditor`,
  `TYPING_PAUSE_MILLIS`), and does not wait for the IDE to save it. The server then reports the
  save, as above.
- The run starts a quarter of a second after the last report of a change on disk for the build
  (`SAVES_MERGE_MILLIS`), so the saves of one moment, such as a Save All, give one run. The two
  waits have different purposes, and the second is short: a run starts a little over one second
  after the last keystroke.
- The run is a quiet run of §5.2: the IDE shows it as a background task with a progress
  indicator, and a balloon only when it fails.

The run is no Gradle sync of the IDE. The schemas follow the edit, but the model of the IDE does
not: a build that the edit includes is not a module of the IDE until Gradle syncs. The plugin does
not start that sync. When it starts a run, it marks the build as changed in the reload tracker of
the IDE, in the entry of Gradle itself (`IdeLinkedGradleBuilds.markChanged`), and not in an entry
of its own as in §5.3. The IDE then follows its setting **Sync project after changes in the build
scripts**: it shows its icon that loads the changes of Gradle, or it starts the Gradle sync
itself. A Gradle sync ends with one more run (§3).

The plugin marks the build when the run starts, and not at the report of an edit: the IDE can
start its Gradle sync at the mark. It marks the entry of Gradle so that the IDE and its setting
decide about the Gradle sync, and the plugin manages only the runs of `xdl-gradle-sync`.

Each run configures the build with Gradle, so the setting costs one such run for each save of a
settings file, and a second one when the IDE starts a Gradle sync for the mark (the `TODO` at
`XdlAutoSync.sync`).

A report that names no linked build shows the warning of the server, as in §5.3. A server that
sends no `onDisk` is older than these reports, and the plugin then makes the offer of §5.3 with
the setting on too. A change of the setting holds from the next run.

### 5.6 A linked build below the directory of the project

The server loads the manifest of a build from the root of a workspace folder, and from no
directory below it (`loadManifestsOnWriter` in `Coordinator.kt` of `:xdl-lsp`). LSP4IJ gives the server the roots of
the project as its workspace folders. A project that links a Gradle build in a directory below its
own, such as a project opened at the parent of the build, then gives the server no folder at the
root of the build. The run of §5.1 writes the manifest there, and the server does not load it: the
scripts and the plugin descriptors of the build get no schemas of the build.

So the plugin adds the root of each linked build to the workspace folders that LSP4IJ gives the
server at its start, next to the folders that LSP4IJ gives by default
(`XdlWorkspaceFolderStrategy`, set in `XdlLanguageServerFactory`).

A build that the user links while the server runs reaches the server only at its next start (§3).
LSP4IJ 0.21.0 sends a running server no further folder when it sent every folder at the start
(the `TODO` at `XdlWorkspaceFolderStrategy`).

## 6. The skills

### 6.1 The source

| Skill | Source |
|---|---|
| `xdl-authoring` (the base skill) | `tools/skills/xdl-lang` of the tools directory. With no tools directory, the copy that the plugin bundles. |
| The Gradle skills | `tools/skills/xdl-gradle-lang` of the tools directory only. |

The plugin bundles the base skill only, from `agents/skills/xdl-lang` of this repository. The
Gradle skills are in gradle/gradle, and the plugin cannot build them.

### 6.2 Air and the IDE's agents

From IntelliJ IDEA 2026.3, the plugin gives the skills through the extension point
`com.intellij.mcpServer.bundledSkillsProvider`, in a configuration file with an optional dependency
on the MCP Server plugin. The JPA plugin of the IDE gives its skills the same way.

- `isProviderAvailable` is true when the project holds a `.xdl` or `.xdls` file.
- `isSkillAvailable` is true for a Gradle skill only when the project has a tools directory.
- `prepareSkillDirectory` copies the skill from its source of §6.1.

The IDE then lists the skills under its bundled skills, and the user installs nothing.

### 6.3 Agents in the terminal

An agent in the terminal reads skills from directories of its own (`.claude/skills`,
`.agents/skills`, `.junie/skills`), and the IDE gives it none. When a project with a `.xdl` file has
a tools directory and none of these directories holds an XDL skill, the plugin shows one balloon
for the project. Its action copies each skill directory of `tools/skills` into `.agents/skills`. The
copies are files of the project, which the user can commit.

For Claude Code, the balloon shows the two commands that add the marketplace of `tools/skills`
(`/plugin marketplace add <tools>/skills`, then `/plugin install xdl-gradle-lang@xdl-gradle`), and
copies nothing into `.claude/skills`. The plugin of the marketplace keeps the hooks of §6.4, which
a copied skill loses. The path of the marketplace changes with the Gradle version of the build.

### 6.4 The hooks

The hooks of the Claude Code plugin `xdl-lang` start a warm server at the start of a session. The
other agents have no such hooks. They need none, since `xdl-lsp-client` starts the server at its
first use.

## 7. The MCP tools

Phase 3 (§9). The plugin registers a `com.intellij.mcpServer.mcpToolset`, in the configuration file
of §6.2. The tools have the names and the results of the verbs of `xdl-lsp-client`:

| Tool | Verb of the client |
|---|---|
| `xdl_validate` | `validate` |
| `xdl_effective` | `effective` |
| `xdl_explain` | `explain` |
| `xdl_catalog` | `catalog` |
| `xdl_model`, `xdl_edit`, `xdl_undo` | `model`, `edit`, `undo` (`docs/specs/edit-planner-for-agents.md`) |
| `xdl_sync` | none: it requests the Gradle sync of §3 and waits for the run of §5.1 |

The running server of the project answers each tool, through LSP4IJ. The answers then include the
unsaved text of the open editors, which a warm server of the client does not see, and no second
server starts.

The base skill gets one rule: when the `xdl_*` tools are present, use them, and use the client
otherwise. A tool returns the JSON that the verb prints, with its format marker, so the reference
files of the skill describe both.

## 8. Trust

Each feature of this document reads the tools directory of §1.1, which a project that is not
trusted does not have. Only the discovery of §3 can run a wrapper, in a trusted project, by the
rule of `docs/specs/intellij-lsp4ij-plugin.md` §4.2. The run of §5.1 starts a Gradle build, which
the IDE's own Gradle sync of the same project did before it.

The balloon action of §6.3 writes files into the project only when the user selects it.

## 9. Phases

1. The fix of §1.2, the service of §1.3, the steps of §3, the terminal environment of §4 and the run of §5.1 with
   the triggers of §5.2. These need IntelliJ IDEA 2026.2, the present `sinceBuild`.
2. The skills of §6.
3. The MCP tools of §7.
4. The design of §5.4, when the second Gradle invocation costs too much.

Each phase adds tests in the style of `XdlServerDiscoveryTest`: the rule apart from the IDE, over
fake tools directories in temporary directories.

## 10. Not verified, and open

What the code of phase 1 leaves out:

- A saved plugin descriptor starts no run (§5.2).
- The offer of §5.3 goes away at the success of the Gradle sync, before the run of §5.1. When that
  run then fails, the manifest stays stale with no offer, and only the balloon of the failed run
  says so (the `TODO` at `XdlGradleSyncListener`).
- A build whose path the server and the IDE spell differently beyond symbolic links, such as by
  the case of a letter, gets the warning and no offer.

Not verified, and open:

- Two things were seen in a sandbox IDE, with a prototype of this code and one demo build, on
  2026-12-03: the run of §5.1 after a Gradle sync and from the action, and the wrapper step of §1.2.
  The code was not run in an IDE since. The tests cover the rules apart from the IDE
  (`GradleSyncIntegrationTest`, `XdlServerDiscoveryTest`), and no test runs the steps in an IDE.
- Seen in the sandbox IDE (IntelliJ IDEA 2026.2.3, macOS) with the Acme Store sample: the run after
  a Gradle sync, the restart of the server (§3), and the offer of §5.3 with a server that knows the
  option. Not seen in an IDE with a window: the environment of §4 in a shell, the balloon of a
  failed run (§5.1), and the run after a Gradle sync that fails. `XdlSchemasReloadTest` checks the
  offer of §5.3 in the headless IDE of the tests: a mark shows the offer and starts no reload, and
  a reload withdraws it.
- A project with builds of two Gradle versions (§1.3) was not run.
- The extension points `bundledSkillsProvider` and `mcpToolset` were read as signatures in the jars
  of IntelliJ IDEA 2026.3. No code ran against them. They can be internal, and can change.
  `bundledSkillsProvider` is in the content module `intellij.mcpserver.skills` of the MCP Server
  plugin, which a plugin that uses `<depends>` cannot load. The plugin needs a content module of its
  own that depends on that module.
- Whether Air and Junie give the tools of `mcpToolset` to their agents without a step by the user.
  The Air plugin of IntelliJ IDEA 2026.3 registers `AcpIdeMcpServerProviderImpl`, which gives the
  IDE's MCP server to its ACP agents, Junie among them. No agent called a tool yet.
- Whether a `shellExecOptionsCustomizer` applies to a process that an agent chat starts outside the
  terminal. When it does not, §7 is the only way to the tools for such an agent.
- Which `JAVA_HOME` the tools of a terminal session take (§4). The plugin can set
  `XDL_LSP_CLIENT_JAVA_HOME`-style variables that only the start scripts read, when gradle/gradle
  adds them. It must not set `JAVA_HOME` for the whole shell.
- The extension point that makes the IDE watch `*.gradle.xdl` as a build script of Gradle (§5.3).
  The notification of the server covers the edits of a declared defaults host only.
- A project with no Gradle build has no client and no `xdl-fmt` for an agent. The plugin can bundle
  their start scripts later, when such projects matter.
