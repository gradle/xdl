# Finding the language server of a build (spec)

Status: normative, implemented in the VS Code, Neovim and Emacs packages, with the gaps of §7. The
IntelliJ plugin follows the same order (§6).

This document specifies how an editor package picks the `xdl-lsp` program that serves a workspace
root. The packages are `editors/code` (VS Code), `editors/nvim` (Neovim), `editors/emacs` (Emacs
and Spacemacs) and `editors/intellij/plugin` (IntelliJ). A Gradle distribution with XDL support
ships the XDL tools in the `tools` directory of its Gradle home, and `./gradlew --print-tools-path`
prints that directory (`docs/specs/xdl-distribution.md`, "Recommendation"). A package asks the
build's Gradle for it before it looks on `PATH`.

The code of each package holds the details of the rule: `discovery.js` in `editors/code`,
`lua/xdl/discovery.lua` in `editors/nvim`, and `xdl-lsp-discovery.el` in
`editors/emacs/spacemacs-layer/xdl/`. Each package keeps the rule apart from its editor wiring, and
tests it with fake wrapper scripts (§5). The README of each package states the rule for its users.

## 1. The rule

For the server of a root, a package takes the first of these steps that gives a program.

1. **The override.** The setting of the package that names a server program (§4). When it is set,
   the package starts that program and looks no further. It is how a user runs a server built from
   the head of this repository.
2. **The build's Gradle.** When the root is in a Gradle build with a wrapper, the package asks the
   wrapper for its tools (§1.1), if the user allows it (§3).
3. **The fallback.** `xdl-lsp` on `PATH`.

When no step gives a program, the package starts no server, and shows the user an error that names
the three ways out: a Gradle with XDL support in the build, `xdl-lsp` on `PATH`, and the override
setting of the package.

### 1.1 The wrapper and its answer

The wrapper of a root is in the nearest directory at or above the root that holds `gradlew`, or
`gradlew.bat` on Windows. The package runs it in that directory:

```
./gradlew --quiet --print-tools-path
```

On Windows it runs `gradlew.bat` through `cmd.exe` in that directory, so a space in the path needs
no quoting. The run gets no standard input. `--quiet` keeps the progress of a download off standard
output, where the wrapper would print it otherwise.

The package reads the run as follows.

| Exit | Output | Answer |
|---|---|---|
| `0` | the last line of standard output is an absolute directory, and its `bin/xdl-lsp` (`bin/xdl-lsp.bat` on Windows) is a program | that program |
| `0` | anything else | the Gradle has no XDL tools |
| non-zero | standard error holds `Unknown command-line option '--print-tools-path'` | the Gradle has no XDL tools: it is older than the option |
| non-zero | standard error holds `has no 'tools' directory` | the Gradle has no XDL tools |
| non-zero, or no start | anything else | a failure, with the exit code and the last line of standard error |

A Gradle with no XDL tools and a failure both lead to the fallback. For no XDL tools the package
logs one line: the build's Gradle has no XDL tools, and a Gradle with XDL support is needed for the
Gradle-specific features. For a failure it logs the exit code and the last line of standard error.

### 1.2 The run

The run never blocks the editor's interface. A first run may download the distribution, which can
take minutes, and has no time limit. While the run lasts, the package says so where the editor
shows a status (§4), and starts no server for the root. A second request for the same root waits
for the same answer, and a second root of the same distribution waits for the same run.

### 1.3 The cache of the answers

The package keeps the answers for the session of the editor, by the `distributionUrl` of the
build's `gradle/wrapper/gradle-wrapper.properties`, read as a Java property value with its escapes
undone. A `distributionUrl` with no URL scheme is a path relative to the properties file, so its key
also holds the wrapper's directory. A build with no properties file is keyed by its wrapper's
directory.

The cache keeps a program and a Gradle with no XDL tools. It does not keep a failure, so a later
start runs the wrapper again, as after a download that the network broke. When the package takes a
program from the cache, it checks that the file still exists and runs the wrapper again when it does
not, as after the Gradle user home was cleaned.

The package reads the properties file each time it looks for the server of a root. A change of the build's Gradle
version changes the `distributionUrl`, so the next start runs the wrapper again. A running server is
not restarted when the properties change. The README of each package says how to restart the server
after a change of the build's Gradle version.

### 1.4 The fallback

The package looks for `xdl-lsp` on the `PATH` of the editor, with the extensions of `PATHEXT` on
Windows. When it finds none, it shows the error of §1 once for each root in a session.

## 2. Why the rule is so

The server of the build's Gradle comes first, since it matches the build. The sync of a build
writes its universe files in the Gradle daemon, in the format of that distribution, and the
`xdl-lsp` of the same distribution reads that format (`docs/specs/multiverse-manifest.md`). A
server of another XDL version can read another format version, and then skips the files. The
`xdl-lsp` of a distribution also has on its classpath the server extensions for Gradle builds,
which the stand-alone `xdl-lsp` lacks: the marking of a `ClassRef` slot, which a client fills with
class names (`docs/specs/intellij-lsp4ij-plugin.md` §4.9), and the class fields of the visual
editor's model (`docs/specs/visual-editor-model.md` §5.1).

The cache is keyed by the `distributionUrl`, since the wrapper installs one distribution for each
URL in the Gradle user home. Builds of one URL then share one Gradle home and one answer. The
wrapper starts a JVM, and a first run downloads, so the package runs it once for each distribution
in a session, and not once for each root or each file.

The run needs the user's trust, since it runs code that the repository chooses. That code is the
wrapper script, and, through the `distributionUrl`, the whole distribution, its server included
(§3).

## 3. Trust

Step 2 runs only for content that the user trusts. Without that trust the package takes the
fallback, and runs no wrapper.

### 3.1 VS Code

The extension runs the wrapper only in a trusted workspace (`vscode.workspace.isTrusted`). Its
`package.json` declares the support of an untrusted workspace as `limited`, with the reason, and
lists `xdl.serverPath` among the `restrictedConfigurations`. In an untrusted workspace, VS Code then
gives the extension only the value of the user settings, and not one that the workspace sets. When
the user grants trust, the extension reads its settings again and looks for the server again. When
it finds another program than the one it runs, it stops the running server and starts that one. An
override of the user settings stays, unless the workspace sets another one.

### 3.2 Neovim

The package asks the user, since the trust database of Neovim does not fit the question (below).
Before the first run of a wrapper, it asks once for its location: `Run ./gradlew of <dir> to find its XDL tools?`, through
`vim.ui.select`. It keeps a yes or a no across sessions, in `xdl/gradlew-answers.json` under
`stdpath("state")`, keyed by the real path of the wrapper's directory. A no leads to the fallback,
with no other question for that location. A question that the user dismisses counts as a no for the
session, and is asked again in the next one. The setting `vim.g.xdl_lsp_gradlew` is `"ask"`, the
default, `"always"` or `"never"`.

The trust database that `:trust` and `vim.secure` manage for `'exrc'` is not used. A file entry
trusts a file by the hash of its content, so a wrapper that a Gradle upgrade rewrites would be asked
about again, and the properties file, which names the code that runs, is another file. A directory
entry is decided by its name alone, and would fit. But the only public query of the database,
`vim.secure.read`, asks the user in the words of `'exrc'` when it holds no answer.

### 3.3 Emacs

The layer asks as Neovim does, with `y-or-n-p`. It keeps the answers in the file of
`xdl-lsp-gradlew-answers-file`, by default `xdl-lsp-gradlew.eld` under `user-emacs-directory`, as
an alist from the true name of the wrapper's directory to `allow` or `deny`. A quit counts as a no
for the session. The setting `xdl-lsp-gradlew` is `ask`, the default, `always` or `never`.

From Emacs 30, the user option `trusted-content` names the files and directories whose code Emacs
may run without a request of the user. In `ask` mode, a wrapper script that `trusted-content`
covers runs with no question, and no answer is kept for it. A kept answer comes before
`trusted-content`.

## 4. Per editor

| | VS Code | Neovim | Emacs |
|---|---|---|---|
| Override | `xdl.serverPath`, empty by default | `vim.g.xdl_lsp_cmd`, a string or a list of the program and its arguments | `xdl-lsp-program`, a string or a list of the program and its arguments |
| Trust setting | the trust of the workspace | `vim.g.xdl_lsp_gradlew` | `xdl-lsp-gradlew` |
| Root | the first workspace folder with the `file` scheme; with no folder, there is no root and step 2 is skipped | the root of `find_root` in `lua/xdl/lsp.lua` | the root of eglot's project, which `project.el` finds; else the directory of the buffer |
| Several roots | one server for the window, found from the first folder; the server gets every folder | one client for each root, each found for its root | one server for each project, each found for its root |
| Status of a run | a progress in the status bar, and a line in the output channel `xdl-lsp` | `vim.notify` | the echo area and `*Messages*` |
| The error of §1 | an error notification with an "Open Settings" button, and the output channel | `vim.notify` at the `ERROR` level | the echo area and `*Messages*` |
| Restart after a change of the build's Gradle | **Developer: Reload Window** | `:lsp stop`, then `:e` in the buffer, since `:lsp restart` reuses the program it started | `M-x eglot-shutdown`, then visit the file again, since `eglot-reconnect` reuses the program it started |

The roots of Neovim and Emacs stop at a `.git` directory or at a VC root before they stop at a
settings file, as the READMEs of the two packages state. The wrapper is looked for from that root
up, and not from the file.

Neovim and Emacs start a server when the program is found. In Emacs a program that the setting or
the cache gives at once starts through `eglot-ensure`, at the end of the command that opened the
file. A program that a run gives starts when the run ends, through `eglot--connect`, since
`eglot-ensure` would wait for the next command in the buffer.

On Windows, VS Code starts a `.bat` program through the shell, with the path quoted.

## 5. Tests

Each package tests the rule with fake `gradlew` scripts in temporary directories, and no network:

- `editors/code`: `node --test` in the package, for `discovery.js` and for the wiring of
  `extension.js` over fakes of the VS Code modules;
- `editors/nvim`: `nvim --headless -u NONE -l editors/nvim/test/discovery_spec.lua`;
- `editors/emacs`: `editors/emacs/test/xdl-lsp-discovery-test.el` under ERT, for
  `xdl-lsp-discovery.el` and for its wiring in `packages.el`.

The tests cover the override, a wrapper above the root, a tools path with a space, each answer of
the table of §1.1, the fallback, the error, the cache of one distribution for two builds, one run
for two requests at once, a cached program that vanished, and the trust of §3.

## 6. IntelliJ

The plugin follows the same order, and takes the Gradle home from the linked Gradle project where
there is one. Its fallback is the server it bundles. The details are
`docs/specs/intellij-lsp4ij-plugin.md`.

## 7. Known gaps

- A wrapper that never exits leaves its root with no server until the editor restarts, since the run
  has no time limit (§1.2). VS Code stops the run when the extension deactivates.
- The packages read less of the properties format than §1.3 states. They take the first
  `distributionUrl` entry and not the last, need a `=` or a `:` after the key, undo only the escape
  of a character by a backslash, and join no continued line. The value is only the key of the
  cache, so two builds of one distribution can then run the wrapper twice. Each reader has its
  `TODO`.
- The Windows paths of §1.1 and §4 have no test. The fake wrappers of §5 are POSIX shell scripts,
  and the Node tests that run them are skipped on Windows.
