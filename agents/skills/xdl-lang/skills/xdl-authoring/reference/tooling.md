# Validation & tooling

## How validation happens

The skill validates a file by shelling out to **`xdl-lsp-client`**, which pulls diagnostics
from the real XDL evaluator and returns them as JSON. This is a deterministic call you make
after each edit — not something ambient.

```
xdl-lsp-client validate [--root <dir>] <file>...
```

- Prints a JSON array of diagnostics to stdout:
  `[{ "file", "severity": "error|warning|info|hint",
      "range": {"line","col","endLine","endCol"} (1-based),
      "message", "source", "code"? }]`
- **Exit codes:** `0` = clean (array is `[]`) · `1` = has diagnostics · `2` = **nothing was
  validated** — **stdout is empty** and stderr carries one line, `xdl-lsp-client: <reason>`
  (plus an indented detail line). Read the reason: `cannot read file` means a path you passed is
  wrong or unreadable (the client pre-flights its inputs, so nothing ran — fix the path and
  re-run); any other reason is a genuine tooling failure (no server/client, timeout, skew) and
  *that* is what degrades you to reference-only mode. A bad path never shows up as a diagnostic
  inside an exit-1 array.
- **stdout is answers only.** Diagnostics (exit 0/1) or a JSON payload (the verbs below) — never a
  failure. So `stdout non-empty` ⇒ the tool answered; a failure is always `exit 2` + stderr.
- The `code` field, when present, is a stable machine-readable token for the defaults/composition
  and quick-fix diagnostic families (e.g. `C-DEFAULT-CONFLICT`, `W-DEFAULT-REDUNDANT`,
  `C-DID-YOU-MEAN`, `R-UNRESOLVED-REFERENCE`) — you can key on it to identify a family, in
  addition to matching the `message` via `errors.md`. Families not yet coded omit it.

Workflow: make the edit → run `xdl-lsp-client validate <file>` → on exit 1, map each
diagnostic via `errors.md`, fix, and re-run until exit 0; on exit 2, read the stderr line — fix the
path if it says `cannot read file`, otherwise degrade to reference-only.
A newly created file needs no special step — the client opens it. Pass real on-disk paths.

## How the server runs

Two binaries, both on `PATH`:

- **`xdl-lsp`** — the language server, run in socket mode (`xdl-lsp --socket …`) so it stays
  warm across many validations.
- **`xdl-lsp-client`** — what you invoke; it connects to that server over a per-workspace Unix
  socket.

A SessionStart hook boots the server (cold-start optimization); if the hook didn't run, the
client **lazy-boots** it on first use. Either way, as long as both binaries are on `PATH`,
validation works.

## Checking whether validation is available

Run `command -v xdl-lsp-client`. A path means live validation is available. A failure means
reference-only mode.

## Schema context for configs

A `.xdl` config only means something against its schema. The client passes the workspace root
(git toplevel by default, or `--root <dir>`) so the server resolves the config against the
`.xdls` schemas under it. Keep a config and the schema it targets in the same workspace/repo, with
the schema not ignored by git: a schema from elsewhere is forgotten by the warm server 30 s after a
validation that opened it.
If diagnostics say "unknown root" when the schema clearly exists, it may be outside the
workspace root — mention that, or pass `--root`.

## Degraded (reference-only) mode

When `xdl-lsp-client` isn't on `PATH`, or a call exits 2 for a **tooling** reason (an exit 2 whose
stderr says `cannot read file` is a bad path you passed, not degraded mode — fix the path and
re-run):

- Still author and read normally, reasoning from `syntax.md` / `semantics.md` and proactively
  checking edits against `errors.md`.
- Tell the user **once** that live validation is off and how to enable it: install the `xdl-lsp`
  and `xdl-lsp-client` binaries and put them on `PATH`. (Keep the notice short; don't repeat it
  within one answer.)

## Effective values, provenance & schema catalog (authoritative)

Beyond `validate`, the CLI has four structured-JSON verbs that surface the evaluator's own answers —
so questions like "what does property P resolve to?", "why does P have value X?", "does this config
only set values that already match the defaults?", and "which roots/extensions are available?"
are **machine-verified, not reasoned**:

```
xdl-lsp-client effective    [--root <dir>] <file>   # resolved value + provenance, whole document
xdl-lsp-client explain      [--root <dir>] <file>   # per-property defaults contributions (the "why")
xdl-lsp-client catalog      [--root <dir>] <file>   # the schema catalog the document resolves against
```

Use these instead of reasoning whenever they're available; only fall back to a reasoned,
flagged-non-authoritative answer when a verb exits `2` for a *tooling* reason (tooling absent / no
tree) — an exit `2` whose stderr says `cannot read file` means the path was wrong. Full JSON shapes
and usage are in **`effective-values.md`**. The same facts are also available inside an editor
(VS Code / IntelliJ / Neovim / Emacs) via **XDL: Show Effective Definition** and **XDL: Explain
Value at Cursor**, plus provenance inlay hints — mention those when the user is in an editor and
wants them inline.
