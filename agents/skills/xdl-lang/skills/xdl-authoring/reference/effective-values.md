# Effective values, provenance & schema catalog

Besides `validate`, `xdl-lsp-client` exposes four **structured-JSON** verbs that surface the
evaluator's own answers — authoritative, not reasoned. Same `--root` discipline as `validate`.

```
xdl-lsp-client effective    [--root <dir>] <config.xdl>   # what the document resolves to (value + provenance)
xdl-lsp-client explain      [--root <dir>] <config.xdl>   # per-property defaults contributions (fold order)
xdl-lsp-client catalog      [--root <dir>] <file>          # the schema catalog the document resolves against
xdl-lsp-client list-scripts  --root <dir>                  # the build's .gradle.xdl scripts (Gradle only)
```

**What each verb accepts** — the verbs are not interchangeable in their input:

- `effective` / `explain` read the document's **evaluated tree**, so they take a **`.xdl` config
  only**. Given a `.xdls` schema they exit `2` with `no effective definition for this document` on
  stderr — a wrong-file-kind result, not a tooling failure.
- `catalog` takes **either** a `.xdl` or a `.xdls`: it only needs the file's schema universe, never
  an evaluation.
- `list-scripts` takes no file at all — just `--root`.
- `validate` (in `tooling.md`) takes both kinds.

**Exit codes:** `0` = success (JSON on stdout) · `2` = unreadable path / wrong file kind / no cached
tree / version skew / tooling unavailable. Unlike `validate`, these never exit `1`.

**The two channels.** On success the payload is on **stdout** and stderr is empty. On exit `2` it is
the reverse: **stdout is empty** and stderr carries one line — `xdl-lsp-client: <reason>`, plus an
indented detail line — and the *reason* is what tells the exit-2 cases apart (see *Degraded mode*
below). So there is never a JSON error object to parse: if you got stdout, you got an answer.

**Every payload leads with `"format": 3`** — the shape version, first field. You don't have to check
it: the client does, and refuses (exit `2`, `xdl-lsp export format mismatch` on stderr) rather than
hand you a payload from a server of a different vintage. So a payload that reached you is one the
number vouches for — but read it TOLERANTLY. The number is a compatibility version for you, not a
count of edits: it changes only when something already documented here **breaks** — a field removed,
renamed, re-typed, or changed in meaning, or a key/enum grammar changed so a reading below stops
working. It never changes for an ADDED field or an added entry. So a key you don't recognise is
additive: ignore it, don't read it as skew or as a reason to stop. Everything described below holds
for as long as `format` reads `2`.

Version history:

- **v1** — the initial four-verb shape. Additive since (2026-08-29): a `defaultsRules` node may come
  from a `[String: default]` preset map (not just a `[default]` rule list), each rule object carrying
  an optional `name` — the invocable preset name, absent for an ambient rule — where such a document
  previously failed the request outright; `explain` paths cross containers with bracketed steps
  (`deps["groovy"].version`, `deps[0].version`); poisoned map entries and poisoned leaves have their
  own entry shapes (both below).
- **v2** (2026-09-20) — `catalog`'s relationship arrays carry dotted qnames (see *`catalog`*
  below). Additive 2026-09-23: record nodes carry `applicableExtensions`. Additive with qualified
  block heads: a `defaultsRules` rule's `head` is spelled as written, so it may be dotted
  (`a.Dep`, `a.Dup & Named`), and a `scope` string spells a trait-intersection member by its qname
  when another member of the same intersection shares its simple name (`trait a.Dup & b.Dup`); two
  `roots` nodes may share a `name` (see *`catalog`*).

The verbs open the document and force a full evaluation before reading, so the result reflects the
current file. As with `validate`, pass `--root <build-dir>` whenever the schema/manifest isn't at
git-toplevel (see `tooling.md`).

## `effective` — the resolved definition

The whole document as a property tree, each property carrying its resolved **value**, **type**, and
**provenance**.

```json
{
  "format": 3,
  "blockName": "greetingApp",
  "root": "Greeting",
  "properties": [
    { "name": "version", "type": "String",
      "provenance": { "kind": "config", "label": "config" },
      "value": { "kind": "primitive", "primitiveKind": "String", "value": "2.0" } },
    { "name": "greeting", "type": "String",
      "provenance": { "kind": "userDefault", "layer": "settings", "scope": "root greetingApp",
                      "label": "settings default for root greetingApp" },
      "value": { "kind": "primitive", "primitiveKind": "String", "value": "Hi" } }
  ],
  "extensions": [ /* activated extensions, same shape as a record */ ]
}
```

- **`provenance.kind`** is one of `config`, `schemaDefault`, `userDefault`, `composed`, `preset`.
  `label` is the same human string the editor/dump shows. `userDefault` adds `layer` (e.g.
  `settings`, `plugin`, `project`) and `scope`; `preset` adds `layer`/`scope` plus the `preset`
  name — the **innermost** preset that supplied the value, *not* necessarily the one the config
  invoked: a leaf delegated through a body reference or a head-refinement chain keeps the inner
  preset's name, definition site, `layer` and `scope` (so a three-hop chain reports three
  different names). Label: `<layer> preset '<name>' for <scope>`. A Gradle concept — see the
  `xdl-gradle-authoring` skill's `defaults.md`.
- **`value.kind`**: `primitive` (`primitiveKind` ∈ `String|Int|Float|Bool|Symbol`, `value` typed),
  `record` (`type` + nested `properties`/`extensions`), `list` (`elements`), `map` (`entries`
  `{key, value}`), `composedList`/`composedMap` (see below), `poison`, `defaultsRules`.
- A **union-typed** property adds a top-level `branch` (the resolved branch type name).
- A **composed** list/map (built from more than one contributor) carries per-element origin +
  composition op + a `removed:` sidecar + poison, full-fidelity:
  ```json
  "value": { "kind": "composedList",
    "elements": [ { "op": "APPEND", "origin": { "kind": "contribution", "document": "…", "layer": "plugin", "rank": 0 },
                    "value": { "kind": "primitive", "primitiveKind": "String", "value": "guava" } } ],
    "removed":  [ { "value": "\"log4j\"", "removedBy": { "kind": "config" }, "addedBy": { "kind": "contribution", … } } ] }
  ```
  A `remove` of a defaults rule or a preset that drops nothing at this position is listed under
  `unmatchedRemoves` (`{value, removedBy}` for a list, `{key, removedBy}` for a map), present only
  when there is one. In a preset this is normal: its `remove` means remove-if-present.
- A property the evaluator **dropped** from a partial tree is simply absent; the authoritative
  errors for it come from `validate`.

## `explain` — per-property contributions (the "why")

Whole document, keyed by **path** (`greeting`, `server.port`, `deps`), each property listing
its `winner` (the same provenance shape) and every user-default **contribution** — in fold order,
low→high priority, **including ones the winner shadows**. A shadowed default still appearing is what
makes "this value already equals its default, drop it" answerable.

```json
{ "format": 3, "blockName": "…", "root": "…",
  "properties": {
    "greeting": {
      "type": "String",
      "winner": { "kind": "config", "label": "config" },
      "contributions": [
        { "kind": "default", "layer": "settings", "scope": "root greetingApp",
          "value": "\"Hi\"", "document": "settings.gradle.xdl" }
      ] } } }
```

Contribution `kind`s: `default` (scalar/union — carries `value`/`branch`), `presence` (a
record-presence marker), `container` (a list/map contribution point — `layer`/`rank`/`document` +
an `ops` summary), `poisoned` (`detail` + `contributors`). A property with no user default in play
still appears, with `contributions: []` — so "no default applies here" is a positive answer.

**Paths cross containers.** A `.` joins a record step; a **bracketed** step crosses a list or map, so
a record that lives only as a map value or a list element still gets one entry per leaf:

```
deps["groovy"].version            # map entry — the key as its .xdl literal
deps[0].version                   # list element — 0-based, in fold order (the order `effective` shows)
deps["groovy"].transitive[0].name # nesting composes
bySym[:alpha].name  byInt[7].name  byStr["com.acme.tool"].name
```

The key is the `.xdl` literal, not its bare text — that is what keeps a `String`, `Symbol` and `Int`
key distinguishable and stops a `.` inside a string key from reading as a separator. Indices are a
point-in-time address: they describe this document as it resolves now, like everything else `explain`
reports. Each such entry carries the same `winner` + `contributions` shape as any other, so a
deep-merged `[String: Dep]` tells you which plugin merged which leaf.

A **poisoned map entry** (no value resolved at all) appears at its own path — `deps["groovy"]` — with
a `poisoned` contribution and **no** `winner` field; a poisoned leaf inside an otherwise-merged record
keeps its `winner` and gains a `poisoned` contribution.

## `catalog` — the schema universe

The resolved registry the document resolves against — roots, extensions, traits, records,
unions, refinements — with the relationships already resolved.

```json
{ "format": 3, "context": "project",
  "roots":  [ { "name": "greetingApp", "qname": "ex.Greeting", "traits": ["ex.Bar"],
                    "applicableExtensions": ["ex.Foo"], "properties": [ { "name":"…","type":"…","optional":false,"hasDefault":true } ] } ],
  "extensions": [ { "name": "foo", "qname": "ex.Foo", "targetTraits": ["ex.Bar"], "bodyTraits": [],
                    "declaredIn": "com.ex:x!foo.xdls", "appliesTo": ["ex.Dep", "ex.Greeting"],
                    "applicableExtensions": [], "properties": [ … ] } ],
  "records":    [ { "name": "Dep", "qname": "ex.Dep", "traits": ["ex.Bar"],
                    "applicableExtensions": ["ex.Foo"], "properties": [ … ] } ],
  "traits":     [ … ], "unions": [ … ], "refinements": [ … ] }
```

This answers discovery directly: which roots/extensions exist, **which extensions apply to a
given root** (`applicableExtensions` / `appliesTo`, already resolved via trait intersection),
which trait an extension targets (`targetTraits`), and which schema declared it (`declaredIn`).
`context` (settings vs project) is present for Gradle scripts.

**Every relationship array carries a dotted qname** — `appliesTo`, `applicableExtensions`, `traits`,
`targetTraits`, `bodyTraits`. Each entry is spelled exactly as the named declaration's own node
spells its `qname`, so `array[i] == node.qname` looks that node up directly: **join, don't search**.
The node you land on answers the rest — the section it sits in is the KIND (`roots` / `records`
/ `extensions` / `traits`), and its `name` is the block name a `.xdl` writes (a root, an
extension) or the simple name (a record, a trait). Several `roots` nodes may share one `name`,
though: a top-level body must then write it qualified by the package of the node's `qname` —
`a.app { … }` for `a.App` — and no top-level head can name a root that is in no package, or
whose package declares that block name twice: renaming its block name is the way to make one, as the
error at the head says (a preset headed by the root's declared name can still reach it). Qnames
are unique across every section, so one entry names exactly one declaration; a simple name is not,
which is why this is a qname: a `for` clause may target a root, a record or another extension,
and `a.Host` (a root) and `b.Host` (a record) — or two records both called `Dep` in different
packages — are all just `"Host"` / `"Dep"` to a reader. An extension node's own
`applicableExtensions` lists what can be written inside *its* body, exactly as a root's does —
and so does a **record**'s, since an extension targeting a trait the record carries splices into
every instance of it. So the field answers "what can I write inside this body" for every kind that
has a body.

`unions` / `refinements` list every alias the universe **declares**, whether or not a property
references it — so the catalog is authoritative for "does this schema define type `X`", not only for
"can I write an `X` somewhere". Transparent aliases (`type Small = Int`) have no entry: they name
the aliased type and nothing else, and properties typed through one read as the underlying type.

## `list-scripts` — the build's scripts (Gradle)

`scripts` is the build-relative path list for the `--root` build only (settings first).
Gradle-specific (it reads the sync manifest); the Gradle skill's own reference covers its use in
cross-script analysis.

```json
{ "format": 3, "scripts": ["settings.gradle.xdl", "app/build.gradle.xdl"] }
```

## Degraded mode

An exit `2` is not automatically "tooling unavailable" — read the stderr line, then check in order:

1. **Path readable?** `cannot read file` means the path you passed is wrong or unreadable — the verb
   never got as far as the document. Fix the path and re-run.
2. **Right file kind?** `no effective definition for this document` on a `.xdls`: `effective`/
   `explain` need a `.xdl` config. Use `catalog` for a schema.
3. **Does the document evaluate?** The same `no effective definition for this document` on a `.xdl`
   means parse/eval errors left no tree. Run `validate` — it is the authoritative answer for those.
4. **Version skew?** `xdl-lsp export format mismatch` means `xdl-lsp-client` and the `xdl-lsp`
   server that answered it are from different builds — the detail line says which side is behind,
   which server answered, and how to stop it. Nothing was answered; tell the user what the detail
   line says, don't work around it.
5. Only then treat it as tooling absent (`xdl-lsp server not available`, `xdl-lsp request failed`):
   fall back to reasoning from `semantics.md` and flag the answer non-authoritative — the same
   escalation `tooling.md` describes.
