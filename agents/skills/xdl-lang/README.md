# xdl-lang

A Claude Code plugin that helps you **create, read, and modify** XDL files — the schema
language (`.xdls`) and the configuration language (`.xdl`). It bundles a single skill,
`xdl-authoring`, that reasons from a curated language reference and, when the XDL toolchain
is installed, validates every edit against the real parser/evaluator.

## What it does

- Create new `.xdls` schemas and `.xdl` configs from scratch.
- Add / remove / modify elements (roots, records, traits, extensions, properties, map
  and list entries, union branches, refinements) in existing files.
- Read and explain a file: what it declares, what an extension provides, what a config sets,
  whether a value matches the schema default.
- Write `///` doc comments — including **doc references**, where a bracketed name (`[Decl]`,
  `[Decl.prop]`, `[Union.[]]`) resolves to what it names instead of staying plain text.
- Reason about what is and isn't legal in each language (e.g. "can an optional property have
  a default?" — no).

## Live validation

After each edit, the skill runs **`xdl-lsp-client validate <file>`**, which pulls diagnostics
from the real XDL evaluator and returns them as JSON; the skill then fixes any errors and
re-validates. Two binaries make this work, both discovered on your `PATH`:

- **`xdl-lsp`** — the language server (validates a file against its schemas).
- **`xdl-lsp-client`** — the thin client the skill shells out to; it talks to a warm
  `xdl-lsp` server over a per-workspace Unix socket.

Without these on `PATH`, the skill still authors and reads from its bundled reference — it just
can't machine-validate (reference-only mode).

### Install both binaries

They build from the XDL repository:

```bash
# from the xdl repo root
./gradlew :xdl-lsp:installDist :xdl-lsp-client:installDist

# put both launchers on your PATH
export PATH="$PWD/lsp/xdl-lsp/build/install/xdl-lsp/bin:$PWD/lsp/xdl-lsp-client/build/install/xdl-lsp-client/bin:$PATH"
# (add that line to your shell profile to persist it)

# verify
command -v xdl-lsp && command -v xdl-lsp-client
```

### How the server runs

- A **SessionStart hook** boots one warm `xdl-lsp --socket …` server per workspace (a
  cold-start optimization); a **SessionEnd hook** tears it down.
- If the hook didn't run (or its server was reaped), the client **lazy-boots** the server on
  first use — so validation works either way as long as both binaries are on `PATH`.
- The socket path is derived deterministically by both the hook and the client from the git
  toplevel (or `$CLAUDE_PROJECT_DIR`/CWD), under `${XDG_RUNTIME_DIR:-$HOME/.cache/xdl}`.
- On Windows, the hooks need a bash with `cygpath`, such as Git Bash, and PowerShell. The hook and
  the client spell the workspace path with `/` and an upper-case drive letter (`C:/work/repo`)
  before they hash it, and the client starts `xdl-lsp.bat`.

### Client contract

`xdl-lsp-client validate [--root <dir>] <file>...` prints a JSON array of diagnostics and
exits **0** (clean) · **1** (has diagnostics) · **2** (nothing validated — stdout is empty and the
reason is on stderr as `xdl-lsp-client: <reason>`; `cannot read file` means a bad input path,
anything else means the tooling is unavailable). Each diagnostic is
`{file, severity, range:{line,col,endLine,endCol} (1-based), message, source, code?}`.

## Install the plugin

```
/plugin marketplace add /path/to/xdl/agents/skills
/plugin install xdl-lang@xdl
```

## Install as an Agent Plugin

This plugin directory also conforms to the [Agent Plugins](https://agent-plugins.org/) v1.0.0
standard (a root `plugin.json` alongside the Claude-specific `.claude-plugin/plugin.json`; the
same `skills/` serves both). On a non-Claude harness that implements Agent Plugins, unpack the
skills zip and point the harness at the `xdl-lang/` directory.

Live validation works the same way on any harness: the skill shells out to
`xdl-lsp-client validate`, which lazy-boots the `xdl-lsp` server itself — so no session hook is
needed (the Claude `SessionStart` hook is only a cold-start optimization). It just needs
`xdl-lsp` and `xdl-lsp-client` on `PATH` (see **Install both binaries** above); without them the
skill runs reference-only, exactly as on Claude.
