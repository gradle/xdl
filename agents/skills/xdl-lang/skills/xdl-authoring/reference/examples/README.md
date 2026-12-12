# Example gallery

Known-valid `.xdls` (schema) and `.xdl` (config) files. Most are copied verbatim from the XDL
repository's tree-sitter example corpus so they stay in sync with the parsers; a few are
gallery-only. Use them as starting roots and as concrete syntax references. Each is minimal
and feature-focused.

## Schemas (`.xdls`)

| File | Use when you need… |
|---|---|
| `java-library.xdls` | the smallest possible root with a couple of defaulted properties |
| `unions.xdls` | union type aliases, union composition, and a structural-inference pair (`This`/`That`) |
| `traits-extensions.xdls` | traits, `with` clauses, extensions with `for`, a trait **intersection** (`A & B`), and the other two `for` targets — an extension (`for Dependencies`) and a record (`for Artifact`) |
| `closed.xdls` | the **`closed`** modifier on a root, a record and an extension — what it withdraws (extension of that body) and what it leaves alone (`with`-clause traits, defaults, evaluation) |
| `version-catalog.xdls` | records, optional map properties, nested unions, and a realistic multi-type schema |
| `doc-comments.xdls` | `///` doc comments on roots, properties, records, and union branches — including doc **references** (`[FooRoot]`, `[FooRoot.bar]`, `[display][Name]`) |

## Configs (`.xdl`)

| File | Use when you need… | Validates against |
|---|---|---|
| `web-app.xdl` | a minimal config that activates an extension (`hotReload`) and sets a trait property | `traits-extensions.xdls` |
| `java-lib.xdl` | lists, nested records inside a list, symbols, and an extension block | a `JavaComponent`-style schema |
| `version-catalog.xdl` | maps (`key: value`), typed records, nested records, and `ref`/version constraints | `version-catalog.xdls` |
| `typed-records.xdl` | structural inference **and** explicit typed records (`This { … }`) in one list | a `This`/`That` union schema |
| `nested.xdl` | deeply nested bodies, lists of maps, mixed record/symbol list elements | — (shape demo) |

## Pairing note

`web-app.xdl` + `traits-extensions.xdls` and `version-catalog.xdl` +
`version-catalog.xdls` are complete schema+config pairs — useful when you want to show or
test end-to-end validation (a config resolved against its schema).
