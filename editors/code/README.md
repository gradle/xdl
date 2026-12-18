# VS Code support for XDL

This package is a VS Code extension for the files of the XDL languages,
`.xdls` (the schema language) and `.xdl` (the configuration language).
It starts the language server `xdl-lsp`, which gives every feature but
the line comments. The extension itself is `extension.js`, which finds
the server with `discovery.js`, with its settings in `package.json` and
the line comments in `language-configuration.json`. This README is the
package's user documentation: how to install it, set it up and use it.

The server gives:

- the highlighting of `.xdls` and `.xdl` files, by semantic tokens;
- the diagnostics of `.xdls` and `.xdl` files;
- hover (the mouse, or `Cmd/Ctrl+K Cmd/Ctrl+I`);
- Go to Definition (`F12`, or `Cmd/Ctrl`+click);
- the type hierarchy of a `.xdls` declaration (**Show Type Hierarchy**
  in the context menu of the editor);
- the completion of properties and of value snippets (`Ctrl+Space`);
- rename across files (`F2`), find references (`Shift+F12`), and the
  outline of a document, with the properties a trait supplies grouped
  under the trait;
- the quick fixes of a conflict of defaults (a poison), in the Quick
  Fix menu (`Cmd/Ctrl+.`). They convert to `reset`, set the value
  explicitly (container ops included), or flip `append` and
  `prepend`.

A poison is a diagnostic with a code and the related information of
each contributor, which the Problems view shows. A default that a
binary plugin contributes is a read-only file, so Go to Definition on
it opens a file. The hints and goto of a union branch work in the rule
bodies of a `[default]` list, as in other bodies.

Eager diagnostics, inlay hints and code lenses are off by default (see
"Configuration").

The extension is tested with VS Code 1.85 and later.

## How the extension finds the server

When it activates, the extension takes the first of these servers:

1. The program of the setting `xdl.serverPath`, when it is set.
2. The server of the build's Gradle. The workspace must be trusted, and
   its first folder must be in a Gradle build with a wrapper: the
   nearest directory at or above the folder that holds `gradlew`
   (`gradlew.bat` on Windows). The extension runs
   `./gradlew --quiet --print-tools-path` there, and starts the
   `bin/xdl-lsp` of the directory it prints (`bin/xdl-lsp.bat` on
   Windows). It needs a Gradle with XDL support, which ships the XDL
   tools. That server reads the files that the sync of the build
   writes, in the format of the build's Gradle.
3. `xdl-lsp` on the `PATH` of VS Code.

One server serves the window. With several folders in the workspace,
the extension finds it from the first folder, and the server gets every
folder. A window with no folder runs no wrapper.

While the wrapper runs, the status bar shows
`XDL: asking the Gradle of <dir> for its tools`. A first run may
download the Gradle distribution of the build, which can take minutes.
The extension starts no server before the run ends. It runs the
wrapper once for each `distributionUrl` of
`gradle/wrapper/gradle-wrapper.properties` in a window. The Output
panel (`Cmd/Ctrl+Shift+U`), under `xdl-lsp`, shows which server
started, and why the build's Gradle gave none. An older Gradle, or one
with no XDL tools, logs that the build's Gradle has no XDL tools.

When no server is found, an error names the three ways out: a Gradle
with XDL support in the build, `xdl-lsp` on `PATH`, or
`xdl.serverPath`.

After a change of the Gradle version of the build, run
**Developer: Reload Window**. The extension does not restart a running
server when the wrapper's properties change.

### Workspace trust

The wrapper and the distribution it downloads are code of the
workspace. The extension runs the wrapper only in a trusted workspace.
In an untrusted workspace, it starts `xdl-lsp` from `PATH`, or the
program of `xdl.serverPath` in your user settings, and ignores a value
that the workspace sets. When you trust the workspace, the extension
reads its settings again and looks for the server again. When it finds
another server than the one that runs, such as the build's, it starts
that one in its place.

### A server built from this repository

To run a server built from the head of this repository, build its
launcher once, from the root of the repository:

```sh
./gradlew :xdl-lsp:installDist
```

The task writes `lsp/xdl-lsp/build/install/xdl-lsp/bin/xdl-lsp`. Set
`xdl.serverPath` to that path. To use it for the workspaces that have
no Gradle with XDL support, put its directory on `PATH` instead, or
link the script:

```sh
ln -sf "$(pwd)/lsp/xdl-lsp/build/install/xdl-lsp/bin/xdl-lsp" ~/.local/bin/xdl-lsp
```

Check that a shell finds it:

```sh
which xdl-lsp
```

## Install the extension

The extension is not on the Marketplace. Each release of it is a file,
`xdl-vscode-<version>.vsix`, attached to a release of the extension on
the [releases page](https://github.com/gradle/xdl/releases), whose
tags start with `vscode-extension-v`. A `SHA256SUMS` file is beside
it, and `gh attestation verify xdl-vscode-<version>.vsix --repo
gradle/xdl` checks that the file was built by the release workflow of
this repository. Install it with:

```sh
code --install-extension xdl-vscode-<version>.vsix
```

or with **Extensions: Install from VSIX…** in the Command Palette.

## Install the dependencies of the extension

In this directory, `editors/code/`:

```sh
npm ci
```

## Run the extension

To run the extension of this directory, run it as a development
extension:

```sh
code --extensionDevelopmentPath="$(pwd)"
```

A second VS Code window opens, with the extension active. Open a
`.xdls` or `.xdl` file to check it:

- A syntax error you type gets a red underline within a second.
- Hovering an identifier shows its kind and its qualified name.
- `Cmd/Ctrl`+click on an identifier opens its declaration.

To install a package of the extension instead:

```sh
npm run package   # writes xdl-vscode-<version>-SNAPSHOT.vsix
code --install-extension xdl-vscode-<version>-SNAPSHOT.vsix
```

`npm run package` runs `package.js`, with the vsce of the dev
dependencies. The package holds the `LICENSE` of the repository, and
its README links to the files of `main`, or to those of the release
tag for a release version. The version of a package that is not a
release ends with `-SNAPSHOT`.

## Comments

`Cmd/Ctrl+/` comments the lines out with `//`, and uncomments them.
VS Code reads a `///` doc comment as commented, so an uncomment strips
it.

Enter in a `//` or `///` comment continues it on the new line, also
after code. The new line gets the same slashes and one space. A run of
more than three slashes is not continued. A `\"` in a raw string reads
as an escape, so `a r"x\" // c` continues no comment. The rules of a
client are in
[`docs/specs/editor-line-comments.md`](../../docs/specs/editor-line-comments.md).

## Configuration

The settings are in the Settings editor (`Cmd/Ctrl+,`), under
**Extensions | XDL**, or in `settings.json`.

| Setting | Default | What it does |
|---|---|---|
| `xdl.serverPath` | empty | The server program to start, in place of the server of the build's Gradle or of `PATH` (see "How the extension finds the server"). In an untrusted workspace, only the value of the user settings counts. |
| `xdl.semanticTokens` | `true` | Highlighting by the server's semantic tokens, the only highlighting of the extension. |
| `xdl.eagerDiagnostics` | `false` | The server evaluates every configuration that a synced universe claims, the `.gradle.xdl` scripts and the plugin descriptors. It does so at each rebuild of the universe, the first included, so their diagnostics show before you open them. It requires a manifest of a sync. On a large workspace, it does more work at the start. |
| `xdl.inlayHints.defaults` | `false` | The defaulted values of a body, at its closing brace. A composed property that folds to an absent value shows there too, as `args ⊕2 defaults`. |
| `xdl.inlayHints.refinements` | `false` | The constraint of a refinement type (`in 1..65535`, `length > 0`), after its value. |
| `xdl.inlayHints.branches` | `false` | The record branch of an anonymous block at a union position, after its `{`. |
| `xdl.inlayHints.extensions` | `false` | The extensions that apply to a body and are not active, at its closing brace. |
| `xdl.inlayHints.composition` | `false` | A chip after each composed property you wrote. It holds `⊕N` for its distinct contributors. Where they apply, it also holds `⊖M` for removed values, `⚠` for a conflict below it, and `→ removed N` for the removals of the configuration. |
| `xdl.inlayHints.preserveLocations` | `true` | A part of a hint navigates through its `InlayHintLabelPart.location`, which VS Code follows with no request to the server. Set it to `false` only to share the settings with a client that ignores `location`, such as LSP4IJ. |
| `xdl.inlayHints.tooltipFormat` | `"markdown"` | The format of the tooltip of a part of a hint. VS Code renders `"markdown"`. Set it to `"plaintext"` only to share the settings with a client that ignores `MarkupContent` in a part. |
| `xdl.provenance.codeLens` | `false` | A code lens above each composed property you wrote, such as `3 contributions · 1 removed · ⚠ 1 conflict — Explain`. |
| `xdl.provenance.documentLens` | `false` | A `Show Effective Definition` lens at the top of each `.xdl` file. The command of the Command Palette does the same in VS Code. |

`refinements` and `branches` show in the rule bodies of a `[default]`
list too.

For `.xdls` and `.xdl` files, the extension sets the default of
`editor.semanticHighlighting.enabled` to `true`, so that the files are
highlighted under every color theme. This default counts above a
value of the setting that names no language. To turn the highlighting
off, set `xdl.semanticTokens` to `false`.

The extension reads the `xdl.*` settings when it activates, and again
when you trust the workspace. After a change, run **Developer: Reload
Window** from the Command Palette.

## Inlay hints

The hints show when the inlay hints of the editor are on, that is,
when the setting `editor.inlayHints.enabled` is `on`, its default, or
`onUnlessPressed`. Then turn on the classes you want. For example,
with `xdl.inlayHints.defaults`, `xdl.inlayHints.refinements` and
`xdl.inlayHints.extensions` on, a `.xdl` file shows the defaulted
values and the applicable extensions at each closing brace. It shows
the constraints after refined values.

`Cmd/Ctrl`+click on a part that names a declaration opens it. Hovering
a part shows its tooltip, which for a declaration is its hover.

## Explain a composed value

In a `.xdl` file, open the Command Palette (`Cmd/Ctrl+Shift+P`) and
run:

- **XDL: Explain Value at Cursor**, for the composed value of the
  property under the cursor;
- **XDL: Show Effective Definition**, for the effective definition of
  the document.

Each opens a file with the server's answer.

With `xdl.provenance.codeLens` on, each composed property you wrote
has a code lens, and clicking it opens the same file as **XDL: Explain
Value at Cursor**. The chip of `xdl.inlayHints.composition` has only a
tooltip.

The server declares the commands `xdl.explainValue` and
`xdl.showEffectiveDefinition`. vscode-languageclient registers them as
VS Code commands under the same ids when the client starts, and the
code lens runs them. The two entries of the Command Palette are
commands of the extension, under other ids. They pass the cursor or
the file to the server's commands.

## Troubleshooting

**The extension does not activate.** In the development window, open
**Help | Toggle Developer Tools**, then its Console. Opening a `.xdls`
or `.xdl` file logs `[xdl-lsp] activating`, and
`[xdl-lsp] launching server: …` when a server is found. Without the
first line, the extension did not load. Check that the Extensions view
lists it, with no error.

**`No xdl-lsp language server found`.** No step of "How the extension
finds the server" gave a server. The Output panel, under `xdl-lsp`,
says why the build's Gradle gave none. Use a Gradle with XDL support in
the build, put `xdl-lsp` on `PATH`, or set `xdl.serverPath`.

**`xdl-lsp failed to start`, with `ENOENT` in the message.** The
program that the message names does not exist. When it comes from
`xdl.serverPath`, fix the setting.

**The extension activates, with no diagnostics, hover or completion.**
Open the Output panel (`Cmd/Ctrl+Shift+U`) and pick `xdl-lsp` in its
list. It shows the log of the server, such as its errors at startup.

**The development window does not show a change to `package.json`.**
Press `Cmd/Ctrl+R` in the development window to reload it, or run
`code --extensionDevelopmentPath="$(pwd)"` again.

## Tests

The tests of the discovery of the server, of its wiring in
`extension.js`, of the links of `package.js`, and of the version in
`package-lock.json`, run with Node.js and need no `npm ci`. In this
directory:

```sh
node --test
```

The tests of the discovery and of the wiring run fake `gradlew` scripts
in temporary directories, and fakes of the VS Code modules. They are
skipped on Windows.
