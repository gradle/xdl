# IntelliJ IDEA support for XDL

IntelliJ IDEA runs the `xdl-lsp` language server through the
third-party [LSP4IJ](https://plugins.jetbrains.com/plugin/23257-lsp4ij)
plugin, which every edition of IntelliJ IDEA can install. There are two
ways to set it up:

- **The XDL plugin**, recommended. It starts the server of your
  project's Gradle distribution, or a server that it bundles, depends on
  LSP4IJ, and registers the file mappings, the initialization options
  with their defaults, the actions of the server's commands, and
  features of its own, such as the Visual editor. Install it, and open
  a `.xdls` or `.xdl` file. See *Install the XDL plugin*.
- **The manual route**, a user-defined language server of LSP4IJ. You
  build the launcher, register it in LSP4IJ's settings, and add the
  mappings and the options yourself. See *The manual route*.

The XDL plugin needs IntelliJ IDEA 2026.2 or later (since-build 262).
CI builds it against IntelliJ IDEA 2026.2.7 and LSP4IJ 0.21.0.
A plugin cannot require a version of another, so LSP4IJ is installed
at its latest version. The manual route works with any IntelliJ IDEA
that LSP4IJ supports.

What you get on both routes:

- Inline diagnostics (parse errors, schema validation, evaluator
  errors) in `.xdls` and `.xdl` files.
- Hover tooltips on every named element (`Ctrl/Cmd-hover` or `Ctrl-Q`).
- Go to Definition (`Ctrl/Cmd-click` or `Ctrl-B`).
- Type Hierarchy on `.xdls` declarations (`Ctrl-H`, or
  Navigate | Type Hierarchy), with the Supertypes and Subtypes tabs of
  LSP4IJ. If `Ctrl-H` does nothing with the caret on a name, see
  *Troubleshooting*.
- Completion of properties and values, with snippets (`Ctrl-Space`),
  and of declarations at the top level of a `.xdls` file.
- The Structure View (`Alt-7`) over declarations and their properties.
  The properties that a trait supplies are grouped under each trait of
  the `with` clause, and a click on a group puts the caret on the
  `with` reference.
- Quick fixes in the ordinary menu (`Alt-Enter`). A conflict of
  defaults has a diagnostic with a code and the contributors as related
  information, which the Problems view shows. Its fixes convert to
  `reset`, set the value explicitly, container ops included, or flip
  the plane of a removal.
- Go to Definition on a default that a binary plugin dependency
  contributes. It opens a read-only file that the server writes.
- Reformat Code, see *Formatting*.

With an initialization option, also:

- Highlighting from semantic tokens, in `.xdls` and `.xdl` files.
- Diagnostics for every configuration of a synced build, without
  opening each file.
- Inlay hints in `.xdl` files: the values of defaulted properties, the
  branch that a union resolved to, the constraints of refinements, the
  extensions that apply, and chips on composed properties.
- A code lens above every composed property that you wrote, with an
  **Explain** action.
- A "Show Effective Definition" lens at the top of every `.xdl` file.

*Initialization options* describes each of them.

## Install the XDL plugin

The plugin is not on JetBrains Marketplace. It is a zip,
`xdl-intellij-<version>.zip`, attached to each release of the plugin
on the [releases page](https://github.com/gradle/xdl/releases), whose
tags start with `intellij-plugin-v`. A `SHA256SUMS` file is beside
it, and `gh attestation verify xdl-intellij-<version>.zip --repo
gradle/xdl` checks that the zip was built by the release workflow of
this repository.

You can also build the zip with
`./gradlew -p editors/intellij/plugin buildPlugin`
(`editors/intellij/plugin/build/distributions/xdl-intellij-<version>.zip`).
CI attaches such a zip to every run of the `test` workflow, as the
`xdl-intellij-plugin` artifact. The version of a zip that is not a
release ends with `-SNAPSHOT`.

1. Install LSP4IJ from Marketplace first (see *Install LSP4IJ*), unless
   it is installed already.
2. In Settings | Plugins, open the gear menu, choose **Install Plugin
   from Disk…**, and pick the zip. IntelliJ may also offer to install
   LSP4IJ at this step, since the plugin requires it.
3. Restart the IDE when it asks.
4. Open any `.xdls` or `.xdl` file. The server starts on the IDE's own
   Java runtime, as *The language server* below describes. It needs no
   JDK, no `PATH` entry and no server definition.

A new build of the plugin installs the same way, over the installed
one.

## What the plugin sets up

- **The language server**, the first of these that it finds:
  1. The program that you name under Settings | Advanced Settings |
     XDL | **Language server program**, such as
     `lsp/xdl-lsp/build/install/xdl-lsp/bin/xdl-lsp` of a build of this
     repository. It is empty at first.
  2. The server of the project's Gradle distribution, when that Gradle
     has XDL support: `tools/bin/xdl-lsp` in its Gradle home. The plugin
     takes the home of a linked Gradle build from the IDE. When the IDE
     has none, for example because the wrapper's distribution is not
     downloaded yet, the plugin runs
     `./gradlew --quiet --print-tools-path` with the nearest `gradlew`
     at or above the root of the build, once for each Gradle
     distribution in an IDE session. A first run can download the
     distribution.
  3. The server that the plugin bundles.

  The plugin looks for the server of a Gradle distribution only in a
  trusted project. Every server runs on the IDE's own Java runtime,
  with `JAVA_HOME` set to it for a program. The bundled server lacks the
  class names of a `ClassRef` slot. When your project's Gradle has no
  XDL tools, the plugin says so in a notification, once while the
  project is open. A server of another version than the plugin, such as
  the server of an older Gradle, can lack a feature of the plugin, or
  serve another version of it. The plugin then says which server runs
  and what to do: in the Visual editor for the Visual editor, in a
  notification for the class names, and in `idea.log` for the refresh
  of the Visual editor after a change to another file. The choice takes effect when the server starts, so
  restart the server after a change of the setting (see
  *Initialization options*). After a Gradle sync, the plugin looks
  again, and restarts the server itself when the build's Gradle gives
  another one.
- **The schemas of a Gradle build.** After each Gradle sync, also one
  that fails, the plugin runs `xdl-gradle-sync` of the project's
  Gradle distribution for the build, as a background task, so that the
  server reads the schemas of the build as Gradle sees them. Tools |
  XDL | **Sync Schemas** runs it for every linked build. When the run
  fails, a notification shows the last line of its output, with an
  action that opens all of it. In a project with several linked
  builds, each run uses the Gradle of its own build. When the server
  reports that an edit, such as one of `settings.gradle.xdl`, can make
  the schemas stale, the IDE shows its icon that loads the changes of
  the build, as for a `settings.gradle.kts`. The plugin then runs the
  Gradle sync and `xdl-gradle-sync`. The IDE does not start this by
  itself, unless you turn on **Sync schemas automatically** under
  Settings | Languages & Frameworks | XDL. The plugin then makes no offer, and runs `xdl-gradle-sync` for
  the build about two seconds after your last keystroke, as a
  background task: it saves the edited file first, since the run reads
  the disk. That run is no Gradle sync. The plugin tells the IDE that the
  build changed, and the IDE then shows its Gradle icon that loads the
  changes, or syncs Gradle itself, as its setting **Sync project after
  changes in the build scripts** says. A server that is older than this report, such as the one of
  an older Gradle distribution, still shows its warning. This needs a
  Gradle with XDL support, in a trusted project.
- **The XDL tools in the terminal.** A new tab of the IDE terminal has
  `tools/bin` of the project's Gradle distribution at the end of its
  `PATH`, and its `tools` directory in `XDL_TOOLS_DIR`. You, or a
  coding agent that you start in the tab, can then run `xdl-lsp-client`,
  `xdl-fmt` and `xdl-gradle-sync` by name, at the version of the
  build's Gradle. A tab that was open before the plugin knew the
  distribution keeps its old environment. This needs a Gradle with XDL
  support, in a trusted project.
- **The mappings** `*.xdls` to `xdls` and `*.xdl` to `xdl`, which you
  cannot change.
- **The file types** XDL and XDLS, with icons of their own. A
  `*.gradle.xdl` script shows the Gradle elephant. A `*.xdl` pattern
  that you added to another file type, such as Text, in
  Settings | Editor | File Types takes precedence. Remove that pattern
  to get the plugin's file type.
- **The initialization options**, with their defaults. See
  *Initialization options*.
- **The actions** Show Effective Definition and Explain Value at Cursor,
  in the Tools | XDL menu and in the editor's popup menu of an `.xdl`
  file. Find Action reaches them, and you can bind them to keys in
  Settings | Keymap. When the server is not running for the file, the
  action says so in a balloon.
- **The Visual editor** of `.xdl` files. See *The Visual editor*.
- **Class names in a `ClassRef` slot.** In a plugin descriptor's
  `implementationClass` and `reactions`, and in any other value of type
  `ClassRef`, completion offers the classes of the project and its
  libraries, and writes the qualified name of the chosen one. In
  `implementationClass`, it offers the top-level classes that implement
  `org.gradle.api.Plugin`, and in `reactions`, the classes that
  implement `org.gradle.api.xdl.Reaction`, when the project has these
  types. Otherwise it offers the classes whose name matches what you
  typed, and none before you type. The classes come from the Java
  plugin of the IDE, and without it the slot offers none. The slot
  needs the server of a Gradle distribution with XDL support. With the
  server that the plugin bundles, it offers no classes, in the text and
  in the Visual editor.
- **Completion on `:`.** Typing `:` where a symbol starts, such as
  after a property name, opens the completion at once, with the members
  of a symbol set or the classes of a `ClassRef` slot. The `:` of a map
  entry (`key:`) opens nothing. Accepting an item replaces the whole
  symbol: Enter replaces it up to the caret, and Tab also replaces the
  rest of it.
- **Reformat Code to the IDE's margin.** See *Formatting*.
- **Indentation on Enter** and **line comments**, see the sections of
  these names.

## The Visual editor

An `.xdl` configuration file opens in one editor with three layouts:
**Text**, **Text and Visual Editor**, and **Visual Editor**. The
buttons of the editor's toolbar switch them, and Text is the default.
Tools | XDL | Open in Visual Editor (`Alt+Shift+V`), also in the
editor's popup menu, shows the Visual editor in the layout that it last
had, or hides it while it shows.
Tools | XDL | Split Visual Editor Vertically puts the text above the
Visual editor, instead of beside it. A `.xdls` schema, and an effective
view that the server writes (`*.effective.xdl`), open in the text
editor only.

The Visual editor shows the document as a tree of its root's
properties, extensions, rules and presets. Each row shows its value,
its state and where the value comes from, with controls that edit the
file. Each edit is a text edit that the server plans, applied to the
document as one undo step. A switch of the root, and an edit that
replaces what you wrote, such as a switch of a union's branch or an
applied preset, shows the change and asks first. The tree follows
every change of the text, whether you typed it, undid it, or another
tool made it. The tree comes from the server, so the Visual editor
shows "Waiting for the XDL language server…" until the server has
started. A server that does not serve the Visual editor at the
version of the plugin gets a message in place of the tree, which names
the server and says what to do, such as to use a newer Gradle with XDL
support or to update the plugin.

- The toolbar has Undo and Redo, a filter, Find (`Cmd+F` on macOS, or
  type in the tree), and two toggles that the IDE remembers: Show code names,
  off at first, and Show documentation, on at first.
- The arrow keys move between rows and open or close them. Enter opens
  a row or edits its value. Delete or Backspace on a row removes the
  item, resets the property or deactivates the extension, at once, and
  Undo brings it back.
- Go to Declaration, on the IDE's shortcut, goes from the selected row
  to its declaration. Jump to Source, on the IDE's shortcut (`Cmd+Down`
  on macOS), opens the text at the row, and Back returns to the row.
- In the split layout, a selected row moves the caret of the text, and
  the caret selects its row.
- The Visual editor lays out its edits to the IDE's right margin, as
  *Formatting* describes.

The full behavior of the Visual editor is in
`docs/specs/visual-editor-ux.md`.

## Initialization options

The server reads its options once, when it starts, from the
initialization options, a JSON object. `lsp/xdl-lsp/README.md`,
"Initialization options", lists every option with its default and its
effect.

**With the plugin**, the options are in the **Initialization Options**
field of the **Configuration** tab, under
Settings | Languages & Frameworks | Language Servers | XDL Language Server.
The field starts with these values, which turn on more than the
server's defaults:

```json
{
  "semanticTokens": true,
  "eagerDiagnostics": false,
  "classRefCompletion": true,
  "editorModelChanged": true,
  "syncMayBeStale": true,
  "inlayHints": {
    "defaults": true,
    "branches": true,
    "refinements": true,
    "extensions": true,
    "composition": true,
    "preserveLocations": false,
    "tooltipFormat": "plaintext"
  },
  "provenance": {
    "codeLens": true,
    "documentLens": true
  }
}
```

`classRefCompletion` and `editorModelChanged` serve the class names of
a `ClassRef` slot and the Visual editor. `syncMayBeStale` makes the
server report a stale sync to the plugin, which then shows the IDE's
icon that loads the changes of the build, and not a warning. Keep
`inlayHints.preserveLocations` false: with `true`, no part of an inlay
hint can be clicked in IntelliJ. If the JSON is not valid, the plugin
starts the server with these values and writes a warning in
`idea.log`. When a new version of the plugin adds an option at the top
level, the server gets its default even if you saved the field before.

**Without the plugin**, the options are in the **Initialization
Options** field of the **Configuration** tab of your `xdl-lsp` server,
under Settings | Languages & Frameworks | Language Servers. Each
section below gives the JSON of one feature. Merge it with the options
that you have.

**After a change**, restart the server. Open the **Language Servers**
tool window (View | Tool Windows | Language Servers). In
**LSP Consoles**, the node under the server is its process, such as
`started pid:1234`. Right-click that node and choose **Stop**, then
right-click it again and choose **Restart**: LSP4IJ 0.21.0 offers
Restart only for a stopped server. It does not restart the server for
you when only the initialization options change.

### Syntax highlighting

The server sends semantic tokens only when asked, so that editors with
their own tree-sitter highlighting, such as Emacs and Neovim, keep
theirs. IntelliJ has no other highlighting for these files:

```json
{
  "semanticTokens": true
}
```

After the restart, a `.xdls` or `.xdl` file shows in color: the
keywords (`root`, `record`, `trait`, `extension`, `with`, `for`,
`closed`, `package`, `import`, `type`, `where`, `true`, `false`), the
type references in property types and in `with` and `for` clauses,
the property declarations and assignments, the segments of package and
import names, the string, number and symbol literals, and the line and
doc comments, a `///` comment with the `documentation` modifier.

The colors come from the *Language Defaults* of your color scheme,
under Settings | Editor | Color Scheme | Language Defaults.

### Workspace-wide diagnostics

By default, the server evaluates a `.gradle.xdl` configuration only
while it is open. With this option, it also evaluates every
configuration that a synced build claims, at each rebuild of its
universe, so that the problems of the whole build show without opening
each file:

```json
{
  "eagerDiagnostics": true
}
```

The option needs a synced build: run `xdl-gradle-sync` first, so that
the server knows which configurations to evaluate. On a very large
build, it does more work at each rebuild.

### Inlay hints

The server sends inlay hints from the evaluated configuration, in five
classes, each turned on by its option:

- `defaults`: the defaulted properties that the configuration does not
  write, at the closing brace of their record, as `name literal`.
  Several in one record are joined with `,` on one line, since
  LSP4IJ shows a hint on one line.
- `branches`: the branch that a union resolved to.
- `refinements`: the constraint of a refinement type, such as
  `in 1..65535`.
- `extensions`: the extensions that apply to a record and are not
  active.
- `composition`: chips on a composed property that you wrote, `⊕N`
  for its distinct contributors, then `⊖M` for those removed, `⚠` for
  a conflict that remains, and `→ removed N` for the removals that
  the configuration makes itself. A composed property that you did not
  write shows under `defaults`, as `args ⊕2 defaults`.

`branches` and `refinements` also show in the rule bodies of a
`defaults [ … ]` list.

```json
{
  "inlayHints": {
    "defaults": true,
    "branches": false,
    "refinements": false,
    "extensions": false,
    "composition": false,
    "tooltipFormat": "plaintext"
  }
}
```

The hints also need the inlay hints of the IDE, under
Settings | Editor | Inlay Hints, where LSP4IJ lists its hints. To check
them, open a `.xdl` file whose schema declares a default, such as
`javaVersion: Int = 17`, and leave that property out of the
configuration. A grey `javaVersion 17` shows at the closing brace of
the body.

The server advertises no inlay hints when every class is off, so the
hints cost nothing then.

`tooltipFormat` sets how the server sends the tooltip of a part of a
hint. `plaintext`, the default, shows Markdown as written, with its
`**` and backticks. LSP4IJ renders the Markdown of such a tooltip
unevenly. To try it, set `"tooltipFormat": "markdown"`, restart the
server and hover a hint. If the tooltip is empty, go back to
`"plaintext"`.

### The composition code lens

`provenance.codeLens` puts a lens above every composed property that
you wrote. It reads `N contributions · M removed · ⚠ K conflicts —
Explain`, with only the parts that apply:

```json
{
  "provenance": {
    "codeLens": true
  }
}
```

LSP4IJ shows a lens of the server as an inline Code Vision item, and a
click on **Explain** runs `xdl.explainValue`. If no lens shows, check
that Code Vision is on, under Settings | Editor | Inlay Hints, where
LSP4IJ lists its lenses. If **Explain** does nothing, the trace of the
server shows whether the `workspace/executeCommand` request went out
(see *Troubleshooting*).

`xdl.explainValue` writes its explanation under
`.gradle/xdl/lsp/explain/` and asks IntelliJ to open it. If it does
not open, the file is there to open by hand.

### The Show Effective Definition lens

`provenance.documentLens` puts a `Show Effective Definition` lens on
the first line of every `.xdl` file that parses. A click runs
`xdl.showEffectiveDefinition` for the document. The option is apart
from `provenance.codeLens`, and you can turn on either or both:

```json
{
  "provenance": {
    "documentLens": true
  }
}
```

The click writes the effective view, a `.xdl` file and its provenance
sidecar, under `.gradle/xdl/lsp/effective/`, and asks IntelliJ to open
the view.

With the plugin, the action Show Effective Definition does the same,
so the lens is optional. On the manual route, the lens is the only way
to run that command (see *Run a command without the plugin*).

## Formatting

Reformat Code (`Ctrl-Alt-L` or `Cmd-Alt-L`) formats a `.xdls` or `.xdl`
file through the server, to the canonical form. Without the plugin,
the lines are at most 100 columns. With the plugin, they follow the
right margin of the IDE's code style, the guide that the editor draws
(Settings | Editor | Code Style, "Hard wrap at"). The Visual editor
lays out its edits to the same margin.

LSP4IJ 0.21.0 has no option of its own to format a file on save.

The `xdl-fmt` program formats files with the same canonical form, for
a pre-commit hook or CI:

```sh
./gradlew :xdl-fmt-cli:installDist
apps/xdl-fmt-cli/build/install/xdl-fmt/bin/xdl-fmt --check src/main/xdl/**/*.xdl
```

## Indentation on Enter

With the XDL plugin, Enter in a `.xdls` or `.xdl` file indents the new
line as the canonical formatter lays the file out, two spaces for each
level. The indent settings of the IDE do not apply, since the files are
plain text to the IDE and the formatter uses two spaces in any case.

- After a line that opens a `{` or `[` block, the new line is one level
  deeper than that line. After any other line, it has the same indent.
  A line that opens and closes a block (`a { b 1 }`) counts for nothing,
  and so does a bracket inside a string or after a `//` comment.
- A new line that starts with `}` or `]` goes to the level of the block
  it closes.
- Enter between `{` and `}`, or between `[` and `]`, puts the caret on
  its own indented line, and the closer on the next line at the outer
  level. This is the shape that IntelliJ gives Java.
- Enter after an unmatched `{` also inserts the `}`. The platform does
  this in every file.

The server gives the indent, through `textDocument/onTypeFormatting`,
so Enter is indented only once the server has started. A `}` or `]`
typed at the start of a line also goes to the level of the block it
closes. Other plain-text files keep the default of the IDE. A
multi-line raw string is not tracked. Reformat Code corrects the rest.

## Line comments

With the XDL plugin, Comment with Line Comment (`Cmd+/` or `Ctrl+/`)
toggles `//` on the selected lines, or on the caret's line. A `///` doc
comment is content, so the toggle comments it out as `// /// …`.

Enter in a `//` or `///` comment continues the comment on the new line,
at the indent of the comment's line. The server gives the continuation,
in the same answer as the indent, so it also needs a running server.
Enter before the comment, between its slashes, or in a string adds no
slashes. The rules are in `docs/specs/editor-line-comments.md`.

## The manual route

The steps below run the server as a user-defined language server of
LSP4IJ. With the XDL plugin installed, you need none of them.

### Build the launcher

From the repository root:

```sh
./gradlew :xdl-lsp:installDist
```

This builds `lsp/xdl-lsp/build/install/xdl-lsp/bin/xdl-lsp`. It needs
a Java 17 or later runtime, from `JAVA_HOME` or `PATH`. Put its
directory on `PATH`, or link the script:

```sh
ln -sf "$(pwd)/lsp/xdl-lsp/build/install/xdl-lsp/bin/xdl-lsp" ~/.local/bin/xdl-lsp
```

Check it:

```sh
which xdl-lsp
```

### Install LSP4IJ

In Settings | Plugins | Marketplace, search for **LSP4IJ**, click
**Install**, and restart the IDE.

### Register `xdl-lsp` as a language server

1. In Settings | Languages & Frameworks | Language Servers, click `+`
   to add a language server.
2. Fill in:
   - **Name:** `xdl-lsp`
   - **Command:** `xdl-lsp`, or its absolute path when it is not on the
     IDE's `PATH` (see *Troubleshooting*)
3. In the **Mappings** tab, under **File name patterns**, click `+`
   and add:
   - Pattern `*.xdls`, Language ID `xdls`
   - Pattern `*.xdl`, Language ID `xdl`
4. Click **OK**. The server starts the next time you open a matching
   file.

Then set the options of the features that you want, as
*Initialization options* describes.

### Check the setup

Open any `.xdls` or `.xdl` file. In the **Language Servers** tool
window, **LSP Consoles** shows the server's process as `started`
while the server runs. Introduce a syntax error, such as a missing
closing brace: a red underline appears within a second. Hover an
identifier: a tooltip shows its kind and its qualified name.

### Run a command without the plugin

The server has two commands for a user: `xdl.explainValue`, with the
arguments `[uri, line, character]`, zero-based, and
`xdl.showEffectiveDefinition`, with `[uri]`. A user-defined server of
LSP4IJ has no way to run a command of the server by name: no Find
Action entry and no key binding. Only a lens runs one. The composition
lens runs `xdl.explainValue`, and the Show Effective Definition lens
runs `xdl.showEffectiveDefinition` (see *Initialization options*). The
actions of the XDL plugin run both.

## Troubleshooting

**The server does not start.** Open the **Language Servers** tool
window (View | Tool Windows | Language Servers) and select the
server's process, the node under the server in **LSP Consoles**. Its
**Traces** tab shows the error that stopped the start, and its
**Logs** tab shows the server's log. On the manual route, the most
common cause is that `xdl-lsp` is not on the `PATH` that the IDE
inherited. Put its absolute path in the **Command** field, or start
IntelliJ from a terminal where `which xdl-lsp` finds it. With the
plugin, the error can name a missing or empty `lib/server` directory,
which a reinstall from a complete zip fixes, or a Language server
program that does not exist, which you correct or clear under
Settings | Advanced Settings | XDL. The context menu of the process has
**Copy Start Command**, and the plugin also writes the command to
`idea.log`, on a line that starts with `xdl-lsp command:`, and the
server it chose on the next line, which starts with `xdl-lsp source:`.

**A `ClassRef` slot offers no class names.** Look for the line that
starts with `xdl-lsp source:` in `idea.log`. `BUNDLED` means that the
plugin found no server of your project's Gradle: its Gradle has no XDL
tools, the project is not trusted, or the wrapper did not answer. The
lines before it say which. `GRADLE_HOME`, `GRADLE_WRAPPER` or `SETTING`
name the server that runs. The line that starts with `xdl-lsp features:`
lists the features that the server announced, and `classRef` is the one
of the class names. The slot also needs the Java plugin of the
IDE.

**No diagnostics appear.** Set **Trace** to `messages` or
`verbose` in the **Debug** tab of the server's settings, and read the
**Traces** tab in LSP Consoles. If `initialize` succeeds but no
`publishDiagnostics` arrives after a `didOpen`, check that the file's
name matches a mapping. LSP4IJ sends no unmapped file to the server.

**The server crashed.** Right-click the server's process in LSP
Consoles and choose **Restart**. If you rebuilt the launcher while
IntelliJ was open, restart the server, as *Initialization options*
describes, so that it loads the new classpath.

**Type Hierarchy (`Ctrl-H`) does nothing.** In IntelliJ IDEA Ultimate,
and in every edition from 2026.1.4 on, IntelliJ ships its own LSP
client. `Ctrl-H` with the caret on a name then does nothing, and
Navigate | Type Hierarchy is greyed out, though the server offers the
feature. The built-in client registers a type hierarchy for every
language, and LSP4IJ reports the word under the caret as an element of
that generic language. IntelliJ then asks the built-in client, which has
no server for `.xdls` and declines, and never asks LSP4IJ, whose
provider is registered for plain text. Until LSP4IJ registers its
provider for that language too
([redhat-developer/lsp4ij#1661](https://github.com/redhat-developer/lsp4ij/issues/1661)),
put the caret on whitespace inside the declaration's body, such as the
indent before a property, and press `Ctrl-H`. With no word under the
caret, IntelliJ falls back to plain text and reaches LSP4IJ, and the
server opens the hierarchy of the declaration around the caret. The
tree then has an extra root with a blank label above the declaration,
since LSP4IJ roots the view on the text under the caret. To confirm
the cause, add
`#com.intellij.ide.hierarchy.actions.BrowseHierarchyActionBase` under
Help | Diagnostic Tools | Debug Log Settings, press `Ctrl-H` on a name,
and look in `idea.log` for a line
`Using provider com.intellij.platform.lsp.impl…LspTypeHierarchyProvider`
followed by `Target: null`.

**The workspace reads the wrong `.xdls` files.** The server reads the
`**/*.xdls` files of the project's root. In a git repository, it lists
them with `git ls-files -co --exclude-standard` when `git` is on
`PATH`, so it honors `.gitignore`. Otherwise it walks the files and
skips `build/`, `.gradle/`, `node_modules/` and the like.

**Roots resolve only while the schema files are open.** IntelliJ sends
the project's content roots to LSP4IJ as workspace folders, so the
server reads the schemas when it starts. A `.xdl` opened outside a
loaded project, or with Open File and no project, gives the server no
workspace folder. The server then takes the top of the file's git work
tree as its workspace, or the file's directory without `git`. If that
misses your schemas, open the file in a project whose content root
holds them, or open one `.xdls` file to give the server its workspace.

**A file that the server wrote does not open.** IntelliJ caches the
file system, so a file that another process writes stays invisible
until its directory is refreshed. A lens click can then fail to open
the effective view the first time, and a Go to Definition in it can
point at a file that IntelliJ says does not exist. When the client
supports it, the server avoids this: it asks the client to create the
view with `workspace/applyEdit`, and IntelliJ then knows the file at
once. LSP4IJ does this when it supports the `create` resource
operation of `applyEdit`. Otherwise the server writes the file itself;
run File | Reload All from Disk, or Reload from Disk on the
`.gradle/xdl/lsp/effective/` directory in the Project view.

## Building the plugin

`editors/intellij/plugin/README.md` describes the build of the plugin,
its tasks and its tests.
