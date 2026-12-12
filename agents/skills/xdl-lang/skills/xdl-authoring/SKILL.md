---
name: xdl-authoring
description: >-
  This skill should be used whenever a request involves XDL files — the schema language
  (.xdls) or configuration language (.xdl). Trigger on phrasings like "create/write an xdl
  schema or xdls", "make an xdl config", "add a root/record/trait/extension/property to
  this xdls", "remove or modify a property in this xdl", "read the xdl at <path> and
  <task>", "read the xdl schema at <path> and tell me what extensions/traits/defaults it
  defines", "what value does this xdl set for <property>", "does this xdl match the schema
  defaults", or any request to create, read, explain, validate, add to, remove from, or
  modify an .xdls/.xdl file — plus legality questions about xdls/xdl (e.g. "can an optional
  property have a default in xdls"). Do NOT trigger for generic xml/yaml/json/toml/properties
  config work that never mentions xdl, xdls, or an .xdl/.xdls file, nor for Gradle-plugin
  codegen — xdlCodegen, generated facades, or a reaction/descriptor compile error — even when it
  is phrased in schema-language terms (unions, records, traits); that is xdl-gradle-plugin-authoring.
---

# XDL authoring

Create, read/understand, and modify XDL schema (`.xdls`) and configuration (`.xdl`) files,
reasoning from a bundled language reference and — when the `xdl-lsp` server is installed —
validating edits live against the real parser/evaluator.

Two languages: **`.xdls`** declares *types* (roots, records, traits, extensions, unions,
refinements, packages); **`.xdl`** writes *values* against a schema. They are intertwined —
a config only means something against its schema — so reading a config often means reading its
schema too.

## Workflow

Follow these steps. Load reference files on demand (don't read them all up front).

### 1. Classify the request
Determine:
- **Intent**: create-from-scratch · read/analyze · add element · remove element · modify
  element · legality question.
- **Language**: `.xdls` (schema) vs `.xdl` (config) — from the file extension or the user's
  words. If a task spans both (e.g. "make this config valid against that schema"), handle
  both.

### 2. Check whether live validation is available (once)
Run `command -v xdl-lsp-client`. If it resolves, live validation is available — you'll run it
after edits (step 6; a runtime exit 2 there can still degrade). If it does not resolve, you are
in **reference-only mode**: tell the user
once, briefly, that live validation is off and how to enable it (install both `xdl-lsp` and
`xdl-lsp-client` on PATH — see `reference/tooling.md`), then continue. Don't repeat the notice
within an answer.

### 3. Load the relevant reference
- Grammar / syntax questions and any authoring → `reference/syntax.md`.
- Legality, "is this allowed", union resolution, traits/extensions, defaults/optional rules →
  `reference/semantics.md`.
- Fixing or anticipating a diagnostic → `reference/errors.md`.
- Starting roots and concrete examples → `reference/examples/` (see its `README.md` for a
  "use when" index; the files are known-valid, copy their shapes).
- How validation/degraded mode works → `reference/tooling.md`.
- Changing an existing `.xdl` with structured edits (`model`, `edit`): `reference/planner.md`.
- Authoritative effective values, provenance ("why is P = X"), or the schema catalog ("which
  roots/extensions exist") → `reference/effective-values.md`.

### 4. Read / analyze
Read the target file(s), plus any related schema (for a `.xdl`, locate its schema by globbing
the workspace for `*.xdls` and matching the config's top-level block name to a root's
block name block — a qualified head `pkg.root` names the one declared in package `pkg`; read that
`.xdls`). Answer the *specific* question, citing `file:line`.
- **Read files with the Read, Glob and Grep tools**, several in one message when you need several.
  The build is the working directory, so call Glob and Grep with no `path` to search it. Never
  point them at a scratchpad or temp folder, which holds none of the build. Do not read files
  through Bash loops, `cd … &&` chains or shell variables. Claude Code refuses those commands
  before they run, and each refusal costs a turn.
- **Structural reads** — "what roots/traits/extensions/properties/declared-defaults does
  this provide?" — are fully answerable by reading + `semantics.md`.
- **Effective-value / provenance / discovery reads** — "what does P resolve to?", "why does P
  have value X?", "does this config only set values matching the defaults?", "which
  roots/extensions are available?" — get a **machine-verified** answer from the JSON export
  verbs (`xdl-lsp-client effective|explain|catalog`, see `reference/effective-values.md`), not a
  reasoned one. Only when the tooling is unavailable (exit 2 with a tooling reason on stderr — an
  exit 2 reading `cannot read file` is just a bad path) fall back to reasoning from `semantics.md` and flag the
  answer non-authoritative. The same facts are also available inside an editor via **Show Effective
  Definition** / **Explain Value**.

### 5. Create / modify
**Structured edits first.** For any change to an existing `.xdl` that an op expresses, do not edit the
text. Run one command, `xdl-lsp-client edit <file> '<ops>'`, with the ops as JSON in one
single-quoted argument. The ops are one op, or an array planned in order. Put every step of one
request in one array. Do not use a heredoc, which the Bash tool refuses. Do not use `--dry-run`,
because `edit` writes and `undo` reverts. Node ids are paths: `port`, `res.cpu`, `deps[1]`,
`env["TZ"]`, and inside a defaults rule or preset `defaults[1].logLevel`. Run `xdl-lsp-client model
--dump <file>` first only for a value the file does not write, or to see ids. A line of it reads `id
"Title": Type  STATE  = value  (source)`. The ops are `set` {node, literal}, `reset`, `override`,
`add`, `activate`, `deactivate`, `switchBranch` {branch, literal?}, `switchRoot` {root},
`addElement` {node, literal or branch, at or index}, `addEntry` {key, literal}, `removeElement`,
`restoreElement`, `moveElement` {index}, `renameKey` {key}, `own`,
`addRule`/`removeRule`/`moveRule`/`setHead` {head}, `addPreset` {key, head}, `removePreset`,
`applyPreset` {preset}, `clearPreset`. A `literal` is `.xdl` text (`"\"x\""`, `":debug"`, `"8080"`).
`"$1.version"` names what op 1 produced. Before you set a property of a record that the file does
not write, `add` that record in the same array. When a switch or a new element requires values that
the request gives (`added` lists them), set them in the same array. Exit 0 means the change was
written and checked. `changed` shows the lines written, and each step's `now` shows the node's new
value and source. No `validate`, sync or `effective` is needed. When the answer has `lost`, the
change removed what it lists. If the request implies that loss (the fields a requested switch cannot
keep), say in your reply what was removed. Otherwise, tell the user and offer to restore it with
`xdl-lsp-client undo <file> <resultSha>`, or restore it and ask. `needs` lists the required values
that are still missing. Ask the user for them. Exit 3 means that the change cannot be done as asked.
Say why. Exit 2 means that the tool failed, or that this install has no edit planner. Then edit
by hand and validate. `reference/planner.md` has the full reference.
This paragraph is enough for most edits. For structured edits, you need no `syntax.md`, `semantics.md`
or `errors.md`. Edit by hand only for new files, `.xdls` schemas, comments and docs, a change that
no op expresses, or when `edit` exits 2. Then validate as step 6 says.

Reason the change from the reference, honoring every applicable rule in `semantics.md`
(e.g. optional-can't-have-a-default; unions are alias-only; an extension applies only where its
`for` clause targets;
config properties use `name value`, not `name: value`).
- **Surgical edits**: change only what's needed. Preserve existing layout, comments, blank
  lines, and declaration order (order is never semantically significant, so don't reorder to
  "tidy"). Match the surrounding style.
- **New files**: start from the closest example in `reference/examples/` and adapt. Put a
  `.xdls` schema and any `.xdl` that targets it in the same workspace so validation can
  resolve the schema.
- Before writing, sanity-check the change against `reference/errors.md` (especially the
  `name value` vs `name: value` distinction between the two languages).

### 6. Validate and self-correct
After creating or editing a `.xdls`/`.xdl` by hand, validate it (when `xdl-lsp-client` is available).
A structured edit (`edit` exit 0) was evaluated before it was written, so it requires no `validate` run.
Pass the real path(s); you can validate several touched files in one call:

```
xdl-lsp-client validate <path-to-file> [<more-files>...]
```

Branch on the **exit code**:
- **0** — clean. Done.
- **1** — the JSON array on stdout lists diagnostics
  (`[{file, severity, range:{line,col,endLine,endCol}, message, source, code?}]`, 1-based
  positions; `file` tells you which input each belongs to). Handle by **severity**:
  - `error` — must fix. Map via `reference/errors.md`, fix, and re-run until no errors remain —
    or, if it reflects a genuine conflict (the schema truly forbids what the user asked), stop
    and explain it rather than fighting the validator.
  - `warning`/`info`/`hint` — surface and judge: report it, fix only if it's a real problem,
    otherwise note it and move on (don't thrash chasing benign warnings).
- **2** — **nothing was validated**: stdout is empty; stderr carries one line,
  `xdl-lsp-client: <reason>` (plus an indented detail). **Read the reason before degrading**:
  - `cannot read file` — a path you passed is wrong or unreadable. The client
    pre-flights its inputs, so no file was checked (this never arrives as a diagnostic inside an
    exit-1 array). Fix the path and re-run; do **not** report the file as clean or degrade.
  - `xdl-lsp export format mismatch` — the `xdl-lsp-client` and the `xdl-lsp` server that
    answered it are from different builds (the detail line says which is behind, which server
    answered, and how to stop it). Tell the user what the detail line says; nothing was answered,
    so don't work around it.
  - anything else (no server/client on `PATH`, timeout) — a genuine tooling failure.
    Fall back to reference-only mode: state that live validation was skipped and that you checked
    the change against the language rules manually.
- **any other exit code** (crash, bad args, client vanished from PATH) — treat as a tooling failure,
  same as the second exit-2 case.

A newly created file needs no special handling — the client opens it itself. In reference-only
mode (no `xdl-lsp-client`), skip the command and reason against `reference/errors.md` /
`reference/semantics.md`.

### 7. Safety
- Confirm before **removing** elements or **overwriting** an existing file.
- When removing, check for dependents first (a removed record/trait/type used elsewhere will
  break references — call that out).

## Quick rule reminders

The mistakes most worth catching before you write:
- A `.xdls` `root` (and `extension`) body is a single named **block name block**, not a bare
  property list — properties live one level in: `root Foo { foo { bar: Bool } }`, not
  `root Foo { bar: Bool }`. A `record` or `trait` body, by contrast, *is* a direct property
  list. (The block name is the element a config starts with.)
- `.xdl` property assignment is `name value` (whitespace). No `:`, no `=`. `:` is map-only.
- `.xdls` property declaration is `name: Type`. Optional is `Type?` and **cannot** have a
  default.
- Unions and refinements are **alias-only** (`type U = A | B`); inline `|` is a syntax error.
- A union takes **at most one branch per primitive type, one list branch and one map branch**,
  and its **named branches must have distinct names**; a refinement counts as its base
  primitive. A union is a **set**: composing unions flattens and merges a type both carry, and
  the distinctness checks above run on the **merged** result (a collision reaching it through a
  nested union alias is caught too).
- A union-typed `.xdl` value resolves by **structural inference**; add a typed head
  `Branch { … }` only when the shape is ambiguous. The head names the **record itself** — a
  transparent alias to a record resolves to that record, while a *refinement* alias is addressed
  by the alias name.
- `default` is a **quotation type**, not a value: the only sanctioned forms are `[default]`
  (anonymous rules) and `[String: default]` (named rules = presets), usable only on a **root**
  property (directly or via a trait it carries). Never a union branch or a scalar; a transparent
  alias to one (`type Rules = [default]`) is fine, a union of them is not.
- A map's **value** may be any type, but its **key** must be a primitive or a refinement of one
  — a record, list, map or union key is not supported (`map key type 'Rec' is not supported: …`).
- An `extension`'s `for` clause targets a **trait**, a **root**, another **extension** or a
  **record** — never a type alias. Every root, record and extension body is extensible by
  default; `closed` is the only opt-out, and `with` just says which traits a body carries.
- A `trait` is not a type — never use it as a property type, and neither is an extension's
  declared name (all declared names share one namespace).
- `///` doc comments are markdown and may carry **doc references**: `[Decl]`, `[Decl.prop]`, a
  bare `[prop]` (a member of the enclosing decl), and `[Union.Branch]` (a list/map branch by shape,
  `[Union.[]]`/`[Union.[:]]`). A root/extension **block name** is reachable only via the
  `[root:name]`/`[extension:name]` prefixes — the only two there are; a bare name never resolves to
  a block name. An unresolved reference is a **warning** rendered as literal text, never a build error.
- Bare identifiers in `.xdl` are legal only as map keys.
- `[]` is the empty list; `[:]` is the empty map.
- `.xdls` identifiers have no internal hyphen; `.xdl` identifiers allow them (map keys).
- One top-level body per `.xdl` file. Its head is a root's block name; when two packages'
  roots share that block name, write it qualified by the package (`a.app { … }`) — the bare name
  is then an error.

## Additional resources

- `reference/syntax.md` — grammar cheatsheet for both languages (property forms, primitives,
  lists/maps, records, aliases, unions, refinements, traits/extensions, packages, doc
  comments and doc references, identifiers).
- `reference/semantics.md` — legality rules to enforce (defaults/optional, traits/extensions,
  trait intersections, nested extensibility, union resolution, refinement predicates, name
  resolution, root and extension block name collisions, error discipline).
- `reference/errors.md` — common mistakes → the real diagnostic → the fix, for both languages.
- `reference/tooling.md` — how live validation works, checking availability, degraded mode, and
  the effective-value/provenance/catalog verbs (summary; full shapes in `effective-values.md`).
- `reference/effective-values.md` — the `effective`/`explain`/`catalog`/`list-scripts` verbs and
  their JSON shapes: resolved values, per-property provenance and contributions, the schema catalog.
- `reference/examples/` — known-valid `.xdls`/`.xdl` gallery with a "use when" index.
