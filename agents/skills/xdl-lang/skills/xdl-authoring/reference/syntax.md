# XDL syntax cheatsheet

Two languages, two file extensions:

- **`.xdls` — the schema language.** Declares *types*: `root`, `record`, `trait`,
  `extension`, `type` aliases (incl. unions and refinements), `package`/`import`. Describes
  what is allowed.
- **`.xdl` — the configuration language.** Writes *values* against a schema. No type syntax;
  types, defaults, and optionality all come from the schema. Describes concrete config.

Property **declaration order is never significant** in either language.

---

## Schema language (`.xdls`)

### Root — a top-level blueprint
```
root JavaLibrary {
  javaLib {          // the "block name block": the top-level element a config starts with
    version: Int = 8
    debug: Bool = true
  }
}
```
A root has exactly one block name block. A config file selects its root by that
block name (`javaLib { … }`), or by the block name qualified with the root's package
(`org.example.javaLib { … }`) — the spelling that picks one root when two packages declare
the same block name (see `semantics.md` → *Root block names*).

### Property forms (inside a body)
```
name: Type          // required
name: Type = value  // required with a default (may be omitted in config)
name: Type?         // optional (may be omitted; NO default allowed — see semantics.md)
```

### Separators (inside a body)
Declarations inside `{ }` are separated by whitespace; a comma is an accepted **optional**
separator, mirroring `.xdl` exactly — `record Point { x: Int, y: Int }` is the inline spelling
of two declarations. Leading, trailing and repeated commas are tolerated — including one between
a `///` run and the declaration it documents — and the canonical formatter drops them, except a
**trailing** comma before the `}`, which tells the formatter to break the block onto several
lines (the same hint a trailing comma gives inside `[ ]`). Outside a braced body a comma is a
syntax error: `with` clauses and extension targets are joined with `&` (`with A & B`), and
top-level declarations take no separator at all.

### Primitive types
`Bool`, `Int`, `Float`, `String`, `Symbol`.

### Containers
```
[T]                 // list of T
[[Int]]             // list of lists
[K: V]              // map from K to V
[String: [Int]]     // map to a list
```

The **value** of a map may be any type. The **key** must be a primitive (`Bool`, `Int`, `Float`,
`String`, `Symbol`) or a refinement of one — a record, list, map or union key is not supported
(`map key type 'Rec' is not supported: …`, R-class, registry build).

### Records — named property bags
```
record Pizza {
  name: String
  tags: [Symbol]?
}
```
Use a record as a property type (`dailySpecial: Pizza`, `regulars: [Pizza]`).

### Type aliases
```
type Port = Int
type Tags = [Symbol]
```

### Union types — alias-only
Unions may ONLY appear on the right of a `type` alias. Inline `|` in a property type is a
syntax error.
```
type StringOrSymbol = String | Symbol
type Nested = StringOrSymbol | Int          // unions compose
type What = This | That                     // union of records
```
A trailing `|` and trailing commas are allowed.

Three rules make every branch **addressable**, because a value has to say which branch it is:

1. **Distinct names.** Two named branches — records and refinement aliases — may not answer to the
   same name. `type U = a.Rec | b.Rec` is an error at the second branch: the only way a
   configuration can pick a branch by hand is a typed head, `Rec { … }`, so the second would be
   unreachable.
2. **One per shape and per primitive kind.** At most one list branch, at most one map branch, and at
   most one branch per primitive (a refinement counts as its base). `type U = [Int] | [String]` is an
   error: a literal is dispatched by its bracket shape, and an empty `[]` cannot tell them apart.
3. **A union is a set.** Composing unions flattens them and merges a type reached twice, so
   `type A = R | S; type B = R | T; type C = A | B` has exactly the branches `R | S | T`. What is
   *not* set behaviour is writing a type twice as direct branches of one declaration (`type U = R | R`,
   or through a transparent alias) — that is a mistake, and is reported as one.

`default` is not a branch of anything: it is a quotation type with no value, so `type U = default | Int`
is an error at the branch.

### Refinement types — alias-only
A primitive base constrained by a predicate:
```
type Port     = Int    where it in 1..65535
type NonEmpty = String where length > 0
type Level    = Symbol where it in [:trace, :debug, :info, :warn, :error]
type SemVer   = String where it matches r"^\d+\.\d+\.\d+$"
```
Predicate vocabulary (closed set): comparisons `== != < <= > >=`; range `it in lo..hi`
(inclusive); set `it in [v1, v2, …]`; `length <op> N` or `length in lo..hi`;
`it matches "regex"`. `where`, `it`, `matches`, `length`, `in` are contextual keywords —
plain identifiers everywhere except inside a `where` clause. The base must resolve to a
primitive; you cannot refine a refinement. A `matches` pattern is also rejected at build if it
has a catastrophic-backtracking (ReDoS) shape — nested unbounded quantifiers (`(a+)+`,
`([a-z]+)*`) or overlapping quantified alternations (`(a|ab)+`).

### Traits & extensions
```
trait JavaComponent { javaVersion: Int }    // a trait may declare properties…
trait HotReloadable                          // …or be a bare capability marker

root WebApp with JavaComponent & HotReloadable {   // `with` = owner carries these traits
  webApp { port: Int = 8080 }
}

extension Dependencies for JavaComponent {   // `for` = where this splices in
  dependencies {
    api: [DependencyNotation]?
    implementation: [DependencyNotation]?
  }
}

extension Snapshots for Dependencies {       // an extension's block is a body too
  snapshots { repo: String }
}

extension Sbom for Library {                 // …and so is every instance of a record
  sbom { license: String? }
}
```
Clause order is uniform: `name` → optional `with <Trait>` → (extensions only)
`for <Trait|Root|Extension|Record>`. `with` means "this body carries these traits" on every
declaration; `for` names where the extension splices in — a trait (every body carrying it), a
root, another extension's block, or every instance of a record. A type alias cannot be a
target. Both clauses accept intersections (`A & B`): after `for`, named bodies are alternatives
and traits are constraints on whichever body matched. Every root, record and extension body
is extensible by default — see `closed` below for the opt-out.

### `closed` — withdrawing a body from extension
`closed` is a **modifier**, spelled before the declaration keyword (after any `///` run):
```
closed root Manifest { manifest { name: String } }
closed record Coordinates { group: String }
closed trait Fixed
closed extension Notes for Fixed { notes { text: String } }
```
It applies to those four forms only — there is no `closed type` (an alias has no body). A closed
body takes no extensions, and naming it after `for` is a schema-build error. See
`semantics.md`.

### Packages
```
package org.gradle.jvm.dsl        // at most one, first line
import org.gradle.jvm.other.dsl   // bring another package's declarations into scope
```

### Doc comments
`///` triple-bar line comments (Markdown) work in **both languages** and attach to the
*following* item — in `.xdls`: the next declaration, property, or union branch; in `.xdl`:
the next top-level body, property assignment, map entry, or list element. Regular `//`
comments exist too but are not doc comments. A `///` anywhere else (e.g. between a property
name and its value) is a syntax error.

#### Doc references (`.xdls`)
Inside a `///` comment, a bracketed name is a **reference** to another declaration — the
editor navigates to it and the generated Java facade carries it as a real javadoc link:

| written | means |
|---|---|
| `[Name]` | the display text *is* the reference |
| `[display text][Name]` | arbitrary display text, explicit target |

`Name` is a dotted path of xdls identifiers, optionally prefixed by a kind:

| form | resolves to |
|---|---|
| `[Decl]` | a root, record, extension, trait, or type alias — own package first, then imports |
| `[pkg.sub.Decl]` | the same, absolutely qualified |
| `[Decl.prop]` | a property of `Decl` — declared in its body or supplied by a trait it carries |
| `[prop]` | the same, written from inside `Decl`'s own docs (on the declaration or on one of its properties) |
| `[Union.Branch]` | a **named** branch of a union alias, by the branch type's simple name (`[BazNotation.String]`, `[BazNotation.Bar]`) |
| `[Union.[]]`, `[Union.[:]]` | the union's **list** / **map** branch, by shape — they carry no name, and a union admits at most one of each |
| `[root:javaLib]`, `[extension:hotReload]` | a root or extension by its declared name **or its block name** — the only way to reach a block name; a bare name never resolves to one. These two are the only prefixes |

Rules worth knowing:
- Whitespace inside the brackets disqualifies the form, so `[not a ref]` is ordinary text —
  and a `[` you escape yourself, `\[T]`, is never a reference.
- Nothing inside an inline code span or a fenced code block is a reference.
- A CommonMark **inline link** — `[Label](https://…)`, `![alt](src)`, `<https://…>` — is not a
  reference and passes through everywhere; arbitrary URLs work.
- Exactly one member segment after the declaration: `[Decl.prop.sub]` does not resolve (name
  the property's type instead).
- A shape ends the path — `[Union.[].x]` is ordinary text — and only a union answers to one.
  Inside the alias's own docs the bare form `[[]]` works, like any other bare member.
- A bare name that is both a member of the enclosing declaration and a declaration in scope is
  the **member**; write `[pkg.Name]` to reach the declaration.
- An unresolved or ambiguous reference is a **warning**, never an error: it renders as the
  literal text you wrote, in the editor and in generated facades alike. Docs never fail a build.
- Renaming follows references: a rename rewrites the **target half** of every resolved
  reference (the `Name`, never the display text of `[display text][Name]`), and find-references
  lists them alongside the declaration's other uses.

```
/// Part of a [FooRoot]; the [bar][FooRoot.bar] property points here.
record Bar {
  /// Choose the [kind][BazNotation] carefully.
  baz: BazNotation
}
```

### Raw strings
`r"…"` — no escape processing, backslashes literal, newlines allowed. Works in both
languages. Great for regexes and Windows paths.

### Identifiers
`.xdls` identifiers are `[a-zA-Z_][a-zA-Z0-9_]*` — **no internal hyphen**.

The ten structural keywords — `package import root record trait extension type with for
closed` — are **contextual**: they are legal names for roots, records, traits, extensions,
type aliases, properties, body block names, package/import/type-ref segments, `with`-clause traits,
`for` targets and union branches. `closed` is a modifier rather than a structural token of its
own, so only a `closed` immediately before `root`/`record`/`trait`/`extension` reads as one;
everywhere else it is an ordinary name.

```
root Manifest {
  manifest {
    type: String                 // a property named `type`
    package: String
  }
}
```

Only seven names are **reserved everywhere**: `Bool Int Float String Symbol true false`. Using
one as a name is `'String' is a reserved keyword`.

One corner needs care: after a union's trailing `|`, a structural keyword followed by another
name reads as a **declaration** — `type X = A |` then `record R { … }` ends the union, while
`type X = A | record` makes `record` a branch. Write the branch qualified (`pkg.record`) if you
need both on adjacent lines.

---

## Configuration language (`.xdl`)

A config is a single top-level block name block matching a root, filled with values.

### Property assignment — `name value`, whitespace-separated
```
javaLib {
  version 8            // NOT `version: 8` and NOT `version = 8`
  debug true
}
```
`:` and `=` are both errors in property position. `:` is valid ONLY inside `[ … ]` map
literals.

### Primitive values
```
bool   true                       // only true/false are reserved words in config
int    42
float  1.0
string "a single line string"
symbol :libs.groovy.api           // a Symbol literal starts with ':'
raw    r"C:\Users\Alice"
```

### Lists — `[ … ]`
```
bools  [true, false]
symbols [
  :a-very-long-symbol,
  :a-shorter-one,                 // trailing comma OK
]
nested [[1, 2, 3], [4, 5, 6]]
```
`[]` is the empty list.

### Maps — `[ key: value, … ]`
```
versions [                       // a [String: String] map
  groovy: "3.0.9",               // identifier key shorthand == "groovy": "3.0.9"
  groovy-core: "3.0.9",          // internal '-' is legal in an identifier key
  "with spaces": "1.0",          // quote keys that aren't valid identifiers
]
temperatures [0: :cold, 50: :warm]   // an [Int: Symbol] map — the key TYPE comes from the schema
switches [true: "on", false: "off"]  // a [Bool: String] map
ratios [0.5: :half, 1.0: :whole]     // a [Float: Symbol] map
```
A key may be written as any value — a literal of any primitive kind (bool, int, float, string,
symbol) or a bare identifier, which is shorthand for the string of the same spelling. Every entry
position takes the same set, so a key kind is never restricted to the first entry. The grammar
does not decide which keys a map accepts; the schema's key type does, and a key type is a
primitive or a refinement of one — so a record, list or nested map at key position reports
`type mismatch: expected String, got record` at that key and the entry is dropped.

One literal, one key type: every key must match the schema's declared `K` (an identifier key
against a non-`String` map is `map key 'groovy' is an identifier; this map expects Int keys`).

`[:]` is the empty map (distinct from `[]`). Keys must be unique; the identifier shorthand
collides with its quoted form (`[foo: 1, "foo": 2]` is invalid), and two spellings of one
number are one key (`[1.0: "a", 1.00: "b"]`).

### Records — anonymous or typed
```
dailySpecial {                    // anonymous record: resolved by property structure
  name "The Meathead Manifesto"
  tags [:meat_lover, :heavy]
}
regulars [
  {name "Tiki Terror", tags [:tropical]},   // inline form, comma/newline separated
  This { id :day },                          // TYPED record: disambiguates a union branch
  That { id :night },
]
```
Use `TypeName { … }` only when structural inference can't pick the union branch.

A **block head** — a top-level body, a typed record, or a `[default]` rule — is `Name (& Name)*`,
and each `Name` may be written **qualified** as `pkg.Name` at any depth. What the qualified name
names depends on the position: at the top level it is a root's **block name** in that package,
everywhere else a **declared** name (a record, root, extension or trait) in that package:
```
shop.pizzaOrder {                   // top-level body: block name `pizzaOrder`, declared in package `shop`
  special a.This { id :day }        // typed record: names `This` in package `a`, absolutely
  defaults [
    a.Buildable & b.Testable { … }  // a rule head: each component qualified independently
  ]
}
```
How each resolves (and the errors when the two spellings are swapped) is in `semantics.md` →
*Names, packages, resolution*. Reach for one only when a bare name is reported ambiguous. (The `root:` /
`extension:` prefixes you meet in `///` **doc references** are that syntax's way of picking which of
a declaration's two names is meant — they are not head syntax, and a head never takes one.)

### Extension blocks
An extension is written just like a nested body, by its block name, inside the definition it
targets:
```
javaLib {
  javaVersion 17
  dependencies {                  // 'dependencies' is an extension applicable here
    implementation [:projects.core]
  }
}
```

### Separators
Inside `{ }` and `[ ]`, newlines and commas are interchangeable separators. Outside
containers, newlines are whitespace. A **trailing** comma before the closing `}` or `]` is the
formatter's "keep this multiline" hint — it applies to braced blocks just as it does to lists
and maps.

### Identifiers
`.xdl` identifiers are `[a-zA-Z_][a-zA-Z0-9_-]*` — **internal hyphens allowed** (needed for
map keys like `groovy-core`). Bare identifiers are legal **only** as map keys; anywhere else
a bare identifier is a syntax error. Only `true`/`false` are reserved here — every schema
keyword (`type`, `package`, `for`, …) is an ordinary name, so a schema property named `type`
is written `type "java"` with no ceremony.
