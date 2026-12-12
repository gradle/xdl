# Emacs support for XDL

This package gives Emacs two tree-sitter major modes for the XDL
languages, and the glue that runs the language server `xdl-lsp` under
eglot:

- `xdls-ts-mode` for the schema language (`.xdls` files);
- `xdl-ts-mode` for the configuration language (`.xdl` files).

The modes use the tree-sitter grammars under `tree-sitter/` of this
repository. They require Emacs 29 or later, built with tree-sitter
(`treesit.el`). This README is the package's user documentation: how
to install it, set it up and use it.

## Prerequisites

Build the grammars once, from the root of the repository:

```sh
./gradlew :tree-sitter:rebuildGrammars
```

The task writes `tree-sitter/tree-sitter-xdls/xdls.so` and
`tree-sitter/tree-sitter-xdl/xdl.so`. When a mode first loads in
Emacs, it links its `.so` into the `tree-sitter/` directory of
`user-emacs-directory`, such as `~/.emacs.d/tree-sitter/`. The link
has the name Emacs looks for, `libtree-sitter-<lang>.so`. A later rebuild
replaces the file the link points at, so it needs no new link.

The paths below write the checkout of this repository as
`/path/to/xdl/`.

## Install in Spacemacs

1. Add the parent directory of the layer to
   `dotspacemacs-configuration-layer-path`:

   ```elisp
   (setq-default
     dotspacemacs-configuration-layer-path
       '("/path/to/xdl/editors/emacs/spacemacs-layer/"))
   ```

2. Add `xdl` to `dotspacemacs-configuration-layers`.

3. Press `SPC f e R` to reload the configuration, then open a `.xdls`
   or `.xdl` file.

The layer declares the two modes and starts `xdl-lsp` in both with
eglot (see "LSP").

## Install in plain Emacs

Add the directories of the two modes to `load-path`, and declare the
modes. With `use-package`:

```elisp
(let ((root "/path/to/xdl/editors/emacs/spacemacs-layer/xdl/local/"))
  (add-to-list 'load-path (concat root "xdls-ts-mode"))
  (add-to-list 'load-path (concat root "xdl-ts-mode")))

(use-package xdls-ts-mode :mode "\\.xdls\\'")
(use-package xdl-ts-mode :mode "\\.xdl\\'")
```

The glue for eglot is in the layer's `packages.el`, which loads
without Spacemacs and before eglot. It loads `xdl-lsp-discovery.el`
from its own directory, which finds the server (see "How the layer
finds the server"). Load it rather than copy its wiring:

```elisp
(load "/path/to/xdl/editors/emacs/spacemacs-layer/xdl/packages.el")
(xdl-eglot-setup)

(dolist (hook '(xdls-ts-mode-hook xdl-ts-mode-hook))
  (add-hook hook #'xdl-lsp-ensure))
```

`xdl-eglot-setup` registers `xdl-lsp` in `eglot-server-programs` for
both modes, with the contact `xdl-lsp-contact`, under the layer's
class `xdl-lsp-server`. It also installs the completion re-trigger
(see "Completion"). Both steps wait until eglot loads. The layer
answers the semantic-token refresh only for a server registered under
its class. If your configuration registers a plain `("xdl-lsp")`
entry and calls `xdl-eglot-setup-completion-trigger`, replace both
with `(xdl-eglot-setup)`. `xdl-lsp-ensure` finds the server of the
buffer, and starts it with eglot when it is found.

Load the source file `packages.el`, and do not byte-compile it.
Compiled in an Emacs that has not loaded eieio, such as `emacs -Q
--batch`, the compiled file signals `void-variable xdl-lsp-server`
when eglot loads.

## Comments

`comment-line` (`C-x C-;`), and `M-;` on a region, comment the lines
out with `// `, and uncomment them. An uncomment reads every run of
slashes as a comment start, so it also strips a `///` doc comment.

In `xdls-ts-mode`, RET in a `//` or `///` comment continues it on the
new line, with the same slashes and blanks. Under evil, `o` and `O`
on a comment line do the same. A comment that follows code on its
line is not continued. `xdl-ts-mode` continues no comment today. The
rules of a client are in
[`docs/specs/editor-line-comments.md`](../../docs/specs/editor-line-comments.md).

## Folding

The third-party
[`treesit-fold`](https://github.com/emacs-tree-sitter/treesit-fold)
package folds nothing in these modes today. It folds only the modes of
its `treesit-fold-range-alist`, which has no entry for `xdls-ts-mode`
or `xdl-ts-mode`. It does not read the `folds.scm` queries of the
grammars. `M-x treesit-fold-mode` then does nothing in their buffers,
until you add an entry for each mode. treesit-fold binds no keys by
default.

## Troubleshooting

**`xdls tree-sitter grammar not found`, or the same for `xdl`.** Run
`./gradlew :tree-sitter:rebuildXdlsGrammar` or `rebuildXdlGrammar`, or
`rebuildGrammars` for both grammars, then restart Emacs. A mode makes
the link to its grammar only when its file loads, and
`M-x revert-buffer` does not load the file again.

**The links point at a stale path.** After you move the checkout,
delete `libtree-sitter-xdls.so` and `libtree-sitter-xdl.so` from the
`tree-sitter/` directory of `user-emacs-directory`. A mode makes its
link again the next time its file loads.

**Emacs without tree-sitter.** `M-: (treesit-available-p)` returns
`t` in an Emacs with tree-sitter. On Debian or Ubuntu, install Emacs
29 or later from backports; on macOS, `brew install emacs-plus@29` or
a later version. An Emacs built without `--with-tree-sitter` cannot
run the modes.

## LSP

The language server `xdl-lsp` gives the diagnostics (parse errors,
schema validation and evaluation errors), and the other features
below, through eglot, which Emacs bundles. The layer registers the
server for both modes. Opening a `.xdls` or `.xdl` file starts it,
with the program that "How the layer finds the server" gives. Without
one, nothing starts, and the tree-sitter features work as before.

These features need no option:

- A conflict of defaults (a poison) is a diagnostic with a `code` and
  the related information of each contributor. flymake shows them
  when you hover the flagged region, and in
  `M-x flymake-show-buffer-diagnostics`.
- Its quick fixes are entries of `M-x eglot-code-actions`: convert to
  `reset`, set the value explicitly (container ops included), and flip
  `append` and `prepend`.
- A default that a binary plugin contributes is a read-only file under
  `.gradle/xdl/lsp/plugin-defaults/`, so `M-.` on it opens a buffer.
- The hints and goto of a union branch work in the rule bodies of a
  `[default]` list, as in other bodies.

On a `.xdls` declaration, `M-x eglot-show-type-hierarchy` (eglot 1.19
or later) lists the traits it carries and the unions that admit it as
a branch. It also lists the declarations that carry it, or the
branches of a union.

### Completion

Accepting the item of a property whose type is a union, such as
`dep`, inserts the property name and opens completion again at the
value. The second list offers one entry for each branch, such as
`Local` and `Remote`.

The layer makes eglot open that second list. It works with company,
the default of Spacemacs, and with any front end of
`completion-at-point`, corfu included. lsp-mode runs the action
itself, so its setup below needs nothing more.

### How the layer finds the server

The layer starts one server for each project. The root of a server is
eglot's project root, which `project.el` puts at the root of a git
repository, and else the directory of the buffer. With no manifest of
a sync, the server reads the `.xdls` files that git does not ignore
under the root. The settings file of the build can be below the root
of its repository, as for an included build or a build inside a
larger repository. Then name the settings files as extra root
markers, and `project.el` stops at the build (Emacs 29 or later):

```elisp
(setq project-vc-extra-root-markers
      '("settings.gradle.xdl" "settings.gradle.kts" "settings.gradle"))
```

For the first buffer of a root, the layer takes the first of these
servers:

1. The program of `xdl-lsp-program`, when it is set: a string, or a
   list of the program and its arguments.
2. The server of the build's Gradle, when the root is in a Gradle build
   with a wrapper: the nearest directory at or above the root that
   holds `gradlew` (`gradlew.bat` on Windows). The layer runs
   `./gradlew --quiet --print-tools-path` there, with no wait, and
   starts the `bin/xdl-lsp` of the directory it prints
   (`bin/xdl-lsp.bat` on Windows). It needs a Gradle with XDL support,
   which ships the XDL tools. That server reads the files that the sync
   of the build writes, in the format of the build's Gradle.
3. `xdl-lsp` on `exec-path`.

While the wrapper runs, the echo area says
`xdl-lsp: Asking the Gradle of <dir> for its XDL tools …`. A first run
may download the Gradle distribution of the build, which can take
minutes. The server starts when the run ends, and the buffers of the
root opened meanwhile join it. The layer runs the wrapper once for
each `distributionUrl` of `gradle/wrapper/gradle-wrapper.properties`
in a session. An older Gradle, or one with no XDL tools, gives the
message that the build's Gradle has no XDL tools, and the layer starts
`xdl-lsp` from `exec-path`. `*Messages*` keeps these lines.

When no server is found, an error names the three ways out, once for
each root in a session: a Gradle with XDL support in the build,
`xdl-lsp` on `PATH`, or `xdl-lsp-program`.

After a change of the Gradle version of the build, run
`M-x eglot-shutdown`, then visit a file of the build again.
`M-x eglot-reconnect` restarts the program that runs. The layer does
not restart a running server when the wrapper's properties change.

#### The question before a wrapper runs

The wrapper and the distribution it downloads are code of the build.
Before the first run of a wrapper, the layer asks:

```
Run ./gradlew of <dir> to find its XDL tools? (y or n)
```

It keeps the answer for that location across sessions, in the file of
`xdl-lsp-gradlew-answers-file`, by default `xdl-lsp-gradlew.eld` under
`user-emacs-directory`. After an `n`, it starts `xdl-lsp` from
`exec-path`, and does not ask again for that location. A `C-g` counts
as an `n` for the session, and the question comes again in the next
one. To change an answer, delete its entry from the file. In Emacs 30
or later, a wrapper that `trusted-content` covers runs with no
question, such as one under a directory of your own code:

```elisp
(setq trusted-content '("~/src/my-builds/"))
```

The option `xdl-lsp-gradlew` sets the question:

```elisp
(setq xdl-lsp-gradlew 'ask)     ; the default: ask once for each wrapper
(setq xdl-lsp-gradlew 'always)  ; run every wrapper, with no question
(setq xdl-lsp-gradlew 'never)   ; run no wrapper
```

#### A server built from this repository

To run a server built from the head of this repository, build its
launcher once, from the root of the repository:

```sh
./gradlew :xdl-lsp:installDist
```

The task writes the launcher
`lsp/xdl-lsp/build/install/xdl-lsp/bin/xdl-lsp`. Name it in your
configuration:

```elisp
(setq xdl-lsp-program "/path/to/xdl/lsp/xdl-lsp/build/install/xdl-lsp/bin/xdl-lsp")
```

To use it for the builds that have no Gradle with XDL support, put its
directory on `PATH` instead, or link the script into `~/.local/bin/`:

```sh
ln -sf "$(pwd)/lsp/xdl-lsp/build/install/xdl-lsp/bin/xdl-lsp" ~/.local/bin/xdl-lsp
```

Emacs takes `PATH` from the process that launches it. When a desktop
launcher starts Emacs, install
[`exec-path-from-shell`](https://github.com/purcell/exec-path-from-shell),
or start Emacs from a terminal in which `which xdl-lsp` finds the
launcher.

### lsp-mode

The layer bundles eglot only, and only its eglot glue finds the
server. To use [`lsp-mode`](https://emacs-lsp.github.io/lsp-mode/)
instead, register the server yourself, with the program it starts. In
a build with a Gradle with XDL support, `./gradlew --quiet
--print-tools-path` prints the directory of its `bin/xdl-lsp`:

```elisp
(with-eval-after-load 'lsp-mode
  (add-to-list 'lsp-language-id-configuration '(xdls-ts-mode . "xdls"))
  (add-to-list 'lsp-language-id-configuration '(xdl-ts-mode . "xdl"))
  (lsp-register-client
   (make-lsp-client :new-connection (lsp-stdio-connection "xdl-lsp")
                    :major-modes '(xdls-ts-mode xdl-ts-mode)
                    :server-id 'xdl-lsp)))
(add-hook 'xdls-ts-mode-hook #'lsp-deferred)
(add-hook 'xdl-ts-mode-hook #'lsp-deferred)
```

### Options of the server

Five features of the server are off by default. The
`initializationOptions` of the client turn them on:

- `semanticTokens`: highlighting by the server. The modes highlight
  with tree-sitter, so most users can leave it off. It highlights a
  `///` doc reference that resolves, such as `[Dependency]`, by the
  kind of declaration it names. Only the server resolves a reference;
  to tree-sitter it is a Markdown link. `eglot-semantic-tokens-mode`
  must be on too, which it is by default from eglot 1.20 (Emacs 31
  bundles eglot 1.24). After each rebuild of the schemas (an edit, a
  sync, the load of a manifest), the server sends
  `workspace/semanticTokens/refresh`. eglot ignores it, and the layer
  answers it for `xdl-lsp`. Each `.xdls` buffer of the server with the
  mode on then requests its tokens again when it is next drawn. Its
  doc references then update with no edit.
- `eagerDiagnostics`: the server evaluates every configuration that a
  synced universe claims, the `.gradle.xdl` scripts and the plugin
  descriptors. It does so at each rebuild of the universe, the first
  included, so their diagnostics show before you open them. It
  requires a manifest of a sync. On a large workspace, it does more
  work at the start.
- `inlayHints`: ghost text from the effective definition, with five
  classes, each with its option:
  - `defaults`: the defaulted values of a body, at its closing brace.
    A container property that composes to an absent value shows there
    too, as `args ⊕2 defaults`.
  - `refinements`: the constraint of a refinement type, after its
    value.
  - `branches`: the union branch of an anonymous record, after its
    `{`.
  - `extensions`: the extensions that apply to a body and are not
    active, before its `}`.
  - `composition`: a chip after a composed property that you wrote.
    It holds `⊕N` for its distinct contributors. Where they apply, it
    also holds `⊖M` for removed values, `⚠` for a conflict below it,
    and `→ removed N` for the removals of the configuration.

  `refinements` and `branches` show in the rule bodies of a
  `[default]` list too. The option `tooltipFormat` gives the format of
  a tooltip. `"plaintext"`, the default, shows its Markdown as
  written, and `"markdown"` sends it as `MarkupContent`.
- `provenance.codeLens`: a code lens above each composed property you
  wrote, with the parts that apply of
  `3 contributions · 1 removed · ⚠ 1 conflict — Explain`. The lens
  runs the command of `xdl-explain-value` (see "Explain a composed
  value").
- `provenance.documentLens`: a `Show Effective Definition` lens at the
  top of each `.xdl` file, which runs `xdl.showEffectiveDefinition`.
  It is for a client that runs a server command only from a lens, such
  as a bare LSP4IJ setup. In Emacs, `M-x
  xdl-show-effective-definition` does the same.

eglot 1.17 (Emacs 30) shows no code lens, so the two lens options
change nothing under eglot. lsp-mode shows them.

#### eglot

eglot sends the value of `eglot-initialization-options`, a generic
function specialized on the class of the server. The layer registers
`xdl-lsp` under its class `xdl-lsp-server`, so you add a method for
that class. `packages.el` defines the class when eglot loads, so load
it before this snippet. Spacemacs loads the layer before
`dotspacemacs/user-config`. In plain Emacs, put the snippet after the
`load` of "Install in plain Emacs".

```elisp
(with-eval-after-load 'eglot
  (cl-defmethod eglot-initialization-options ((_ xdl-lsp-server))
    ;; tooltipFormat "markdown" renders **bold** / backticks via MarkupContent
    ;; in a client that shows label-part tooltips; eglot 1.17 (Emacs 30) shows
    ;; none. Use "plaintext" when sharing config with an LSP client that
    ;; ignores MarkupContent on label parts.
    '(:semanticTokens t
      :eagerDiagnostics t
      :inlayHints (:defaults t :branches t :refinements t :extensions t
                   :composition t :tooltipFormat "markdown")
      :provenance (:codeLens t))))
```

Then run `M-x eglot-shutdown`, and open a buffer again, for the server
to read the new options.

Do not define the class `xdl-lsp-server` yourself. The layer defines
it, and answers the semantic-token refresh for it. Remove a definition
of the class from your configuration, and an entry of
`eglot-server-programs` for the two modes. To give an absolute path or
a wrapper script, set `xdl-lsp-program` (see "A server built from this
repository").

eglot 1.17 (Emacs 30) turns its minor mode `eglot-inlay-hints-mode` on
in each buffer it manages, after the mode hooks have run. It has no
global mode, and shows only the text of a hint part: no tooltip, and
no navigation from a part.

The recipe below fails today. While no server of the project runs,
its hooks signal `No current JSON-RPC connection`. The mode hooks
after them then do not run, such as an `eglot-ensure` hook added
before them. With a server, it does what eglot already does:

```elisp
(add-hook 'xdls-ts-mode-hook #'eglot-inlay-hints-mode)
(add-hook 'xdl-ts-mode-hook #'eglot-inlay-hints-mode)
```

#### lsp-mode

`lsp-register-client` takes `:initialization-options`:

```elisp
(with-eval-after-load 'lsp-mode
  (add-to-list 'lsp-language-id-configuration '(xdls-ts-mode . "xdls"))
  (add-to-list 'lsp-language-id-configuration '(xdl-ts-mode . "xdl"))
  (lsp-register-client
   (make-lsp-client
    :new-connection (lsp-stdio-connection "xdl-lsp")
    :major-modes '(xdls-ts-mode xdl-ts-mode)
    :server-id 'xdl-lsp
    :initialization-options
    (lambda ()
      (list :semanticTokens t
            :eagerDiagnostics t
            :inlayHints (list :defaults t :branches t
                              :refinements t :extensions t
                              :composition t
                              ;; lsp-mode renders MarkupContent tooltips on
                              ;; inlay-hint label parts. Set to "plaintext"
                              ;; only when sharing config with a client that
                              ;; ignores MarkupContent on label parts.
                              :tooltipFormat "markdown")
            :provenance (list :codeLens t))))))

(setq lsp-inlay-hint-enable t)
(add-hook 'xdls-ts-mode-hook #'lsp-deferred)
(add-hook 'xdl-ts-mode-hook #'lsp-deferred)
```

`lsp-inlay-hint-enable` turns the hints on in every buffer. lsp-mode
shows them when the server has the capability and the option is
non-nil.

### Explain a composed value

`packages.el` defines two commands over the explain commands of the
server:

- `M-x xdl-explain-value` explains the composed value at point. It
  runs the command of the lens of `provenance.codeLens`.
- `M-x xdl-show-effective-definition` shows the effective definition
  of the buffer.

Each asks eglot to send a `workspace/executeCommand`. The server
writes its answer to a file under `.gradle/xdl/lsp/explain/` of the
build, or under `.gradle/xdl/lsp/effective/` for the effective
definition. It then sends `window/showDocument`, and eglot opens the
file. To bind the commands to keys:

```elisp
(define-key xdl-ts-mode-map (kbd "C-c C-e") #'xdl-explain-value)
(define-key xdl-ts-mode-map (kbd "C-c C-d") #'xdl-show-effective-definition)
```

<details>
<summary>Calling the server command without the layer</summary>

```elisp
(let* ((pos (eglot--pos-to-lsp-position))
       (server (eglot--current-server-or-lose)))
  (eglot-execute-command server "xdl.explainValue"
                          (vector (eglot--path-to-uri (buffer-file-name))
                                  (plist-get pos :line)
                                  (plist-get pos :character))))
```

</details>

### Troubleshooting the server

**`xdl-lsp` does not start.** `*Messages*` holds the reason, such as
`No xdl-lsp language server found` or the failure of the wrapper.
When a server started, `M-x eglot-events-buffer` shows its JSON-RPC
messages.

**The server crashed.** Run `M-x eglot-shutdown`, then open the buffer
again. After a rebuild of the launcher, shut the server down the same
way, so that it runs with the new classpath.

## Formatting

The canonical formatter of XDL is in the program `xdl-fmt` and in the
server's `textDocument/formatting`. Both give the same result.

### Build the formatter

```sh
./gradlew :xdl-fmt-cli:installDist
```

The task writes the launcher
`apps/xdl-fmt-cli/build/install/xdl-fmt/bin/xdl-fmt`. Put it on
`PATH` as for `xdl-lsp`.

### Format on save with eglot

`eglot-format-buffer` sends `textDocument/formatting`. Add it to
`before-save-hook` in each mode:

```elisp
(add-hook 'xdls-ts-mode-hook
          (lambda () (add-hook 'before-save-hook #'eglot-format-buffer nil t)))
(add-hook 'xdl-ts-mode-hook
          (lambda () (add-hook 'before-save-hook #'eglot-format-buffer nil t)))
```

### Format on save with apheleia

[`apheleia`](https://github.com/radian-software/apheleia) runs a
formatter program, with no language server.

The recipe below fails today. apheleia runs `xdl-fmt` on standard
input with no `--lang`, so `xdl-fmt` exits with `2` and formats
nothing. Use format on save with eglot instead.

```elisp
(with-eval-after-load 'apheleia
  (push '(xdl-fmt . ("xdl-fmt")) apheleia-formatters)
  (push '(xdls-ts-mode . xdl-fmt) apheleia-mode-alist)
  (push '(xdl-ts-mode . xdl-fmt) apheleia-mode-alist))
(add-hook 'xdls-ts-mode-hook #'apheleia-mode)
(add-hook 'xdl-ts-mode-hook #'apheleia-mode)
```

### Format once

`M-x eglot-format-buffer` formats the buffer through the server. In a
shell, `xdl-fmt -w path/to/file.xdl` rewrites a file, and `xdl-fmt
--check path/to/file.xdl` exits with `1` when the file would change
and with `2` when it does not parse, for CI or a pre-commit hook. Both read standard input to its end
first today, so in a terminal each waits for Ctrl-D. The usage of
`xdl-fmt` is in
[`apps/xdl-fmt-cli/README.md`](../../apps/xdl-fmt-cli/README.md).

## Tests

ERT tests check the layer's answer to
`workspace/semanticTokens/refresh`, and the registration of
`xdl-eglot-setup`. Most of them are skipped without
an eglot with semantic tokens (Emacs 31). From the root of the
repository:

```sh
emacs -Q --batch -l editors/emacs/test/xdl-semantic-tokens-refresh-test.el -f ert-run-tests-batch-and-exit
```

Other ERT tests check how the layer finds the server, with fake
`gradlew` scripts in temporary directories and no network:

```sh
emacs -Q --batch -l editors/emacs/test/xdl-lsp-discovery-test.el -f ert-run-tests-batch-and-exit
```
