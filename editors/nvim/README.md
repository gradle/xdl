# Neovim support for XDL

This package is a Neovim plugin for the files of the XDL languages,
`.xdls` (the schema language) and `.xdl` (the configuration language).
It has the layout of a standard plugin:

- `ftdetect/xdl.lua` gives the two filetypes, `xdls` and `xdl`;
- `ftplugin/xdls.lua` and `ftplugin/xdl.lua` turn on tree-sitter
  highlighting and folding, and start the client of the language
  server `xdl-lsp`;
- `lua/xdl/lsp.lua` starts the client, with the program that
  `lua/xdl/discovery.lua` finds (see "How the plugin finds the
  server"), and `test/` holds the tests of the discovery;
- `parser/xdls.so` and `parser/xdl.so` are links to the grammars that
  `:tree-sitter:rebuildGrammars` builds;
- `queries/xdls/` and `queries/xdl/` hold the highlight, fold, indent
  and injection queries of the grammars.

The plugin requires Neovim 0.10 or later, for `vim.keycode`, inlay
hints and the type hierarchy. This README is the package's user
documentation: how to install it, set it up and use it.

## Prerequisites

Build the grammars once, from the root of the repository:

```sh
./gradlew :tree-sitter:rebuildGrammars
```

The `parser/*.so` entries of the plugin link to the files the task
writes. Neovim loads a grammar once in a session, so it reads a
rebuilt grammar in the next session.

## Install

The recipes below write the checkout of this repository as
`/path/to/xdl/`.

### lazy.nvim

```lua
{ dir = "/path/to/xdl/editors/nvim", name = "xdl-nvim" }
```

### packer.nvim

```lua
use("/path/to/xdl/editors/nvim")
```

### Plain `init.lua`

```lua
vim.opt.runtimepath:append("/path/to/xdl/editors/nvim")
```

Open a `.xdls` or `.xdl` file to check the highlighting and folding.
Every fold is open at first (`foldlevel` 99). `zM` closes them all,
and `za` toggles the fold under the cursor.

## Comments

`gc` and `gcc` comment lines out with `// `, and uncomment them. An
uncomment of a `///` doc comment leaves one slash, so `/// doc`
becomes `/ doc`.

In a `.xdls` buffer, Enter in a `//` or `///` comment continues it on
the new line. So do `o` and `O` on a comment line. A `////` run
continues as `///`, and a comment that follows code on its line is not
continued. A `.xdl` buffer continues no comment today. The rules of a
client are in
[`docs/specs/editor-line-comments.md`](../../docs/specs/editor-line-comments.md).

## Troubleshooting

**No highlighting.** `:checkhealth vim.treesitter` lists the parsers
`xdls` and `xdl`, with the path of each `.so` under `parser/`, and the
queries of each. When a parser is missing, check that
`parser/xdls.so` and `parser/xdl.so` point at files, and that the
grammars are built.

**No folding.** `:set foldmethod?` shows `expr` in the buffer. The
ftplugins set the fold options in the window that loads the buffer,
and again in each later window of the buffer. When another plugin
sets `foldmethod` after them, run `:e` to run the ftplugin again.

## LSP

The language server `xdl-lsp` gives the diagnostics (parse errors,
schema validation and evaluation errors), and the other features
below. The ftplugins start it with `vim.lsp.start`, with the program
that "How the plugin finds the server" gives. Without one, they start
nothing, and the tree-sitter features work as before.

These features need no option:

- A conflict of defaults (a poison) is a diagnostic with a `code` and
  the related information of each contributor, which
  `vim.diagnostic.open_float()` shows.
- Its quick fixes are entries of `vim.lsp.buf.code_action()`: convert
  to `reset`, set the value explicitly (container ops included), and
  flip `append` and `prepend`.
- A default that a binary plugin contributes is a read-only file under
  `.gradle/xdl/lsp/plugin-defaults/`, so going to its definition, with
  `CTRL-]`, opens a buffer.
- The hints and goto of a union branch work in the rule bodies of a
  `[default]` list, as in other bodies.

### How the plugin finds the server

The plugin starts one client for each root. In Neovim 0.12, the root
of a buffer is the nearest directory that holds `.git`, from the
directory of the buffer up. Without one, it is the nearest that holds
`settings.gradle.xdl`, `settings.gradle.kts` or `settings.gradle`, and
else the current directory. A build below the root of its git
repository then gets the repository's root, so the server does not
read the manifest of the build's sync. With no manifest of a sync, the
server reads the `.xdls` files that git does not ignore under the
root.

For the first buffer of a root, the plugin takes the first of these
servers:

1. The program of `vim.g.xdl_lsp_cmd`, when it is set: a string, or a
   list of the program and its arguments.
2. The server of the build's Gradle, when the root is in a Gradle build
   with a wrapper: the nearest directory at or above the root that
   holds `gradlew` (`gradlew.bat` on Windows). The plugin runs
   `./gradlew --quiet --print-tools-path` there, with no wait, and
   starts the `bin/xdl-lsp` of the directory it prints
   (`bin/xdl-lsp.bat` on Windows). It needs a Gradle with XDL support,
   which ships the XDL tools. That server reads the files that the sync
   of the build writes, in the format of the build's Gradle.
3. `xdl-lsp` on `PATH`.

While the wrapper runs, a message says
`xdl-lsp: Asking the Gradle of <dir> for its XDL tools …`. A first run
may download the Gradle distribution of the build, which can take
minutes. The client starts when the run ends, and the buffers of the
root opened meanwhile attach to it. The plugin runs the wrapper once
for each `distributionUrl` of `gradle/wrapper/gradle-wrapper.properties`
in a session. An older Gradle, or one with no XDL tools, gives the
message that the build's Gradle has no XDL tools, and the plugin
starts `xdl-lsp` from `PATH`.

When no server is found, an error names the three ways out, once for
each root in a session: a Gradle with XDL support in the build,
`xdl-lsp` on `PATH`, or `vim.g.xdl_lsp_cmd`.

After a change of the Gradle version of the build, stop the client
with `:lsp stop xdl-lsp` (Neovim 0.12), or
`:lua vim.lsp.stop_client(vim.lsp.get_clients({ name = "xdl-lsp" }))`,
and run `:e` in the buffer.
`:lsp restart` and `:LspRestart` of nvim-lspconfig restart the program
that runs. The plugin does not restart a running client when the
wrapper's properties change.

### The question before a wrapper runs

The wrapper and the distribution it downloads are code of the build.
Before the first run of a wrapper, the plugin asks, with
`vim.ui.select`:

```
Run ./gradlew of <dir> to find its XDL tools?
```

It keeps the answer for that location across sessions, in
`xdl/gradlew-answers.json` under `stdpath("state")`. After a "No", it
starts `xdl-lsp` from `PATH`, and does not ask again for that
location. A question that you dismiss counts as a "No" for the
session, and is asked again in the next one. To change an answer,
delete its entry from the file. The option `vim.g.xdl_lsp_gradlew`
sets the question:

```lua
vim.g.xdl_lsp_gradlew = "ask"     -- the default: ask once for each wrapper
vim.g.xdl_lsp_gradlew = "always"  -- run every wrapper, with no question
vim.g.xdl_lsp_gradlew = "never"   -- run no wrapper
```

Set the options before the first `.xdls` or `.xdl` buffer opens.

### A server built from this repository

To run a server built from the head of this repository, build its
launcher once, from the root of the repository:

```sh
./gradlew :xdl-lsp:installDist
```

The task writes the launcher
`lsp/xdl-lsp/build/install/xdl-lsp/bin/xdl-lsp`. Name it in your
configuration:

```lua
vim.g.xdl_lsp_cmd = { "/path/to/xdl/lsp/xdl-lsp/build/install/xdl-lsp/bin/xdl-lsp" }
```

To use it for the builds that have no Gradle with XDL support, put its
directory on `PATH` instead, or link the script into `~/.local/bin/`:

```sh
ln -sf "$(pwd)/lsp/xdl-lsp/build/install/xdl-lsp/bin/xdl-lsp" ~/.local/bin/xdl-lsp
```

On a `.xdls` declaration, `vim.lsp.buf.typehierarchy('supertypes')`
lists the traits it carries and the unions that admit it as a branch.
`vim.lsp.buf.typehierarchy('subtypes')` lists the declarations that
carry it, or the branches of a union.

### Completion

Completing a property whose type is a union inserts the property name,
and opens the popup again. It offers one item for each branch, such as
`Local` and `Remote`. The server asks for this with the client action
`editor.action.triggerSuggest`. The plugin runs it with nvim-cmp, with
blink.cmp, and with the built-in completion of Neovim 0.11 or later
(`vim.lsp.completion`). With any other frontend, the name is inserted,
and `<C-x><C-o>` opens the list of branches when no popup opens. After
a plain omni completion, none opens today (Neovim 0.12).

### Options of the server

Five features of the server are off by default. The `init_options` of
the client turn them on:

- `semanticTokens`: highlighting by the server. The plugin highlights
  with tree-sitter, so most users can leave it off.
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
  runs the command of `:XdlExplain` (see "Explain a composed value").
- `provenance.documentLens`: a `Show Effective Definition` lens at the
  top of each `.xdl` file, which runs `xdl.showEffectiveDefinition`.
  It is for a client that runs a server command only from a lens, such
  as a bare LSP4IJ setup. In Neovim, `:XdlEffective` does the same.

The ftplugins pass the table `vim.g.xdl_lsp_init_options` to
`vim.lsp.start` as `init_options`. Set it in your configuration
before the first `.xdls` or `.xdl` buffer opens:

```lua
vim.g.xdl_lsp_init_options = {
  semanticTokens = true,
  eagerDiagnostics = true,
  inlayHints = {
    defaults = true,
    branches = true,
    refinements = true,
    extensions = true,
    composition = true,
    -- Neovim's renderer shows no inlay-hint tooltip; "markdown" is for
    -- a client that renders MarkupContent tooltips on label parts.
    -- Switch to "plaintext" if you're sharing settings with an editor whose
    -- LSP client ignores MarkupContent on label parts.
    tooltipFormat = "markdown",
  },
  provenance = {
    codeLens = true,
  },
}
```

Neovim shows the inlay hints when its renderer is on. To turn it on
in each buffer of a client:

```lua
vim.api.nvim_create_autocmd("LspAttach", {
  callback = function(ev)
    if vim.lsp.inlay_hint then
      vim.lsp.inlay_hint.enable(true, { bufnr = ev.buf })
    end
  end,
})
```

`:lua vim.lsp.inlay_hint.enable(true)` turns it on in every buffer.
The renderer shows only the text of a hint, with no tooltip of a part
(Neovim 0.12). A hint is virtual text, so `K` and `CTRL-]` read the
text of the buffer at the cursor, not the hint.

### Explain a composed value

The `.xdl` ftplugin defines two commands, local to the buffer, that
ask the server to explain a composed value:

- `:XdlExplain` explains the composed value under the cursor. It runs
  the command of the lens of `provenance.codeLens`.
- `:XdlEffective` shows the effective definition of the document.

The server writes its answer to a file under
`<build>/.gradle/xdl/lsp/explain/`, or under
`<build>/.gradle/xdl/lsp/effective/` for `:XdlEffective`. It then
sends `window/showDocument`, and Neovim 0.10 or later opens the file.

With `provenance.codeLens` on, the lens is another way to run the
explanation. Neovim shows a lens as virtual text, which a click does
not run. From Neovim 0.12, `vim.lsp.codelens.enable(true, { bufnr = 0 })`
shows the lenses of a buffer, and `grx` runs the lens of the cursor's
line. Before 0.12, `vim.lsp.codelens.refresh({ bufnr = 0 })` shows
them, and `vim.lsp.codelens.run()` runs the lens:

```lua
vim.keymap.set("n", "<leader>ce", vim.lsp.codelens.run)
```

<details>
<summary>The <code>workspace/executeCommand</code> request, without the ftplugin</summary>

```lua
local params = vim.lsp.util.make_position_params()
vim.lsp.buf_request(0, "workspace/executeCommand", {
  command = "xdl.explainValue",
  arguments = { params.textDocument.uri, params.position.line, params.position.character },
})
```

</details>

### Troubleshooting the server

**`xdl-lsp` does not start.** `:checkhealth vim.lsp` lists the active
clients with their commands, as does `:LspInfo` of nvim-lspconfig.
When `xdl-lsp` is not among them, `:messages` holds the reason, such
as `No xdl-lsp language server found` or the failure of the wrapper.

**No diagnostics.** `:lua vim.print(vim.lsp.get_clients())` lists one
client with `name = "xdl-lsp"`. When it does and no diagnostic shows,
read the log at `:lua vim.print(vim.lsp.log.get_filename())`, which holds
the standard error of the server, its errors at startup included.

**The server crashed.** Stop the stale processes (`pkill -f xdl-lsp`),
and open the buffer again. After a rebuild of the launcher, restart
the client with `:lsp restart` (Neovim 0.12), or `:LspRestart` of
nvim-lspconfig.

## Formatting

The canonical formatter of XDL is in the program `xdl-fmt` and in the
server's `textDocument/formatting`. Both give the same result.

### Build the formatter

```sh
./gradlew :xdl-fmt-cli:installDist
```

Put `apps/xdl-fmt-cli/build/install/xdl-fmt/bin/` on `PATH`, or link
its `xdl-fmt`.

### Format on save with the server

`vim.lsp.buf.format()` sends `textDocument/formatting`. Run it from a
`BufWritePre` autocommand:

```lua
vim.api.nvim_create_autocmd("BufWritePre", {
  pattern = { "*.xdls", "*.xdl" },
  callback = function() vim.lsp.buf.format({ async = false, timeout_ms = 1000 }) end,
})
```

### Format on save with conform.nvim

[`conform.nvim`](https://github.com/stevearc/conform.nvim) runs a
formatter program. With `lsp_format = "fallback"`, it formats with
`xdl-fmt`, and with the server when `xdl-fmt` is not on `PATH`:

```lua
require("conform").setup({
  formatters_by_ft = {
    xdls = { "xdl_fmt" },
    xdl = { "xdl_fmt" },
  },
  formatters = {
    xdl_fmt = {
      command = "xdl-fmt",
      stdin = true,
      args = function(self, ctx)
        return { "--lang", ctx.filename:match("%.xdls$") and "xdls" or "xdl" }
      end,
    },
  },
  format_on_save = { lsp_format = "fallback", timeout_ms = 1000 },
})
```

### Format once

`:lua vim.lsp.buf.format()` formats the buffer through the server. In
a shell, `xdl-fmt -w path/to/file.xdl` rewrites a file, and `xdl-fmt
--check path/to/file.xdl` exits with `1` when the file would change
and with `2` when it does not parse, for CI or a pre-commit hook. Both read standard input to its end
first today, so in a terminal each waits for Ctrl-D. The usage of
`xdl-fmt` is in
[`apps/xdl-fmt-cli/README.md`](../../apps/xdl-fmt-cli/README.md).

## Tests

The tests of the discovery of the server run in a headless Neovim,
from the root of the repository:

```sh
nvim --headless -u NONE -l editors/nvim/test/discovery_spec.lua
```

They run fake `gradlew` scripts in temporary directories, with no
network.
