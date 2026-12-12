# <picture><source media="(prefers-color-scheme: dark)" srcset="docs/brand/xdl-logo-dark.svg"><img src="docs/brand/xdl-logo-light.svg" alt="" width="24" height="24"></picture> XDL – Extensible Data Language

XDL is a two-tier, type-safe, constraint-driven configuration system meant as the next-generation configuration framework for the Gradle build tool. A single declarative language to rule them all!

First, there is a **Declarative Schema Language** used to define structural configuration roots via a rich type system, along with their capabilities and extensions via a system of traits and type constraints.

Second, there is a **Declarative Configuration Language** that allows users to instantiate these roots into concrete definitions, adhering strictly to the rules defined in their schema.

# How The Schema And Configuration Language Work Together

> [!TIP]
> Run `./gradlew serve` to start a local web playground and try out the examples as you go.

## Root

A **root** is a blueprint for a definition that is meant to be instantiated with data.

In its most basic form it simply declares the root type name and its structure:

```schema

root JavaLibrary {
  javaLib {
  }
}
```

Which can be used to instantiate a definition in the configuration language like so:

```configuration
javaLib {
}
```

## Properties

A root is similar to a `record` type (yet to be defined) in which it can carry a set of **properties**:

```schema

root JavaLibrary {
  javaLib {
    version: Int
  }
}
```

Which can then be set in the configuration language like so:

```configuration
javaLib {
  version 8
}
```

The above definition is **valid** since it **conforms** to the root schema as it associates `javaLib.version` with the integer value **8**.

The following definition is not valid as it tries to associate `javaLib.version` with the `String` value `"42"`:

```configuration
javaLib {
  version "42"
}
```

The following definition is not valid as the property `version` is missing:

```configuration
javaLib {
}
```

Every declared property must be present in the definition unless the schema gives it a **default value** or makes it **optional**.

Property declarations inside `{ }` are separated by whitespace, and a comma is an accepted
**optional** separator — exactly as in the configuration language, where `{ a 1, b 2 }` and
`{ a 1 b 2 }` mean the same thing ([Separators And Newlines](#separators-and-newlines)). So
`record Point { x: Int, y: Int }` is the inline spelling of the same two declarations written on
their own lines, and a leading, trailing or repeated comma is tolerated too. Commas carry no
meaning of their own — the canonical formatter drops them — with one exception that is the same
one lists have: a **trailing** comma before the closing `}` tells the formatter to make the block
multiline, exactly as it does for a list.

### Default Value

A default value can be given in the property declaration:

```schema

root JavaLibrary {
  javaLib {
    version: Int = 8
  }
}
```

A property with a given default value can be omitted from the definition without invalidating it:

```configuration
javaLib {
}
```

In this case, the **effective definition** of `javaLib.version` would be the integer value `8` and its **provenance** would be given as the property declaration in the schema.

A different value of the correct type can still be given in a definition without invalidating it:

```configuration
javaLib {
  version 17
}
```

In this case, the **effective definition** of `javaLib.version` would be the integer value `17` and its **provenance** would be given as the property value in the definition.

### Optional Property

A property can be declared **optional** via a question mark following its type:

```schema

root JavaLibrary {
  javaLib {
    version: Int?
  }
}
```

An optional property can be omitted from the definition without invalidating it:

```configuration
javaLib {
}
```

In this case, the **effective definition** of `javaLib.version` is **undefined** and thus has no **provenance**.

A value of the correct type can still be given in a definition without invalidating it:

```configuration
javaLib {
  version 9
}
```

In this case, the **effective definition** of `javaLib.version` would be the integer value `9` and its **provenance** would be given as the property value in the definition.

Note that **an optional property cannot be given a default value in the schema declaration**.

## Names And Keywords

Identifiers are ASCII. The schema language spells them `[a-zA-Z_][a-zA-Z0-9_]*`; the configuration
language additionally allows an internal `-` (`[a-zA-Z_][a-zA-Z0-9_-]*`), so hyphenated map keys
like `groovy-core: "v"` are legal there.

The ten **structural keywords**, `package`, `import`, `root`, `record`, `trait`, `extension`,
`type`, `with`, `for` and `closed`, are **contextual**. Roots, records, traits, extensions, type
aliases, properties, body block names, qualified-name segments, `with`-clause traits, extension
`for` targets and union branches may be spelled with them. At most name positions, a name is
required, as after `record`, after a `.` or after a `///` run in a property list. There, one of
these words is that name. At two positions, a name is optional. In a property list, one of these
words with no `///` run before it is a property's name only when a `:` follows it. After a
union's `|`, one followed by a name may be a branch or the start of the next declaration, the
corner below.

`closed` is the one that is not a structural token itself but a **modifier** in front of one
(`closed root T { … }`, see [Closing a body](#nested-extensibility)). Only a `closed`
immediately before `root`, `record`, `trait` or `extension` reads as the modifier; everywhere
else it is an ordinary name.

```schema
root Manifest {
  manifest {
    type: String
    package: String
    for: Coordinates
  }
}

record Coordinates {
  with: Int
  closed: Bool = false
}
```

```configuration
manifest {
  type "java"
  package "org.example"
  for {
    with 1
  }
}
```

One corner is an open question, the reading of a structural keyword followed by a name after a
union's `|`. The two parsers of the schema language read it differently today. The Kotlin parser
always reads the start of a declaration, which ends the union at the `|`. So `type X = A | record`
on one line with `record R { … }` on the next is a syntax error, reported at `R`. The tree-sitter
grammar reads a branch wherever only that reading lets the rest of the document parse. It parses
the same document as a branch named `record` and a record `R`. Where only the declaration parses,
as in `type X = A |` followed by `record R { … }`, both parsers read the declaration.

For a branch named `closed`, the Kotlin parser's reading also disagrees with the rule for `closed`
above. It reads a `closed` followed by a name, a keyword included, as the modifier of the next
declaration. So `type U = A | closed`, with `type X = Int` or `closed root T { … }` on the next
line, is a syntax error. The tree-sitter grammar follows the rule for `closed` in both documents,
and parses each with a branch named `closed`. Before `root`, `record`, `trait` or `extension`, both
parsers read the modifier, as the rule says.

Until the question is settled, a keyword-named branch can be spelled qualified (`pkg.record`), or
written before another branch of its union, as in `type X = record | A`. Both parsers then read
it as a branch.

Seven names stay **reserved everywhere**: the five primitive type names `Bool`, `Int`, `Float`,
`String`, `Symbol` and the two boolean literals `true` and `false`. `true`/`false` are reserved in
the configuration language too — a configuration could never spell such a name bare — and the
primitive names live in the *type* namespace rather than the syntax, so a record named `String`
would be unreachable wherever a type is expected. Using one as a name is an error, which reads
`'String' is a reserved keyword` where a name is required. Configurations reserve nothing else:
every schema keyword is an ordinary identifier in a `.xdl` document.

## Separators And Newlines

In the configuration language, a newline separates two items inside braces and brackets, as a
comma does. Spaces, tabs and carriage returns may stand between any two tokens. A `//` comment
runs to the end of its line, and the newline after it is a newline like any other. Wherever a
newline may stand, blank lines and comment lines may stand too, and wherever a separator may
stand, a run of separators may. In the schema language, a newline is only whitespace, and a comma
is an optional separator in a property list (see [Properties](#properties)).

Inside the braces of a block, a separator is optional before, between and after the property
assignments. So `javaLib { version 8, debug true }`, `javaLib { version 8 debug true }` and the
two assignments on lines of their own are the same block.

Inside the brackets of a list or a map, two elements or two entries are separated by at least one
newline or comma, and `[1 2]` is an error. A separator may also stand after the `[` and before the
`]`, so `[1, 2,]` is valid, and so is `[,]`, the empty list. In the empty map `[:]`, separators may
stand on both sides of the `:`.

In a map entry, no newline stands between the key and its `:`. Whether a separator may stand
after the `:` is an open question. Today the Kotlin parser accepts a newline or a comma there, and
reads `[a:, 1]` as `[a: 1]`. The tree-sitter grammar refuses both.

A property's name and its value are separated by whitespace where the name would otherwise run
into the value, as in `version 8`. No space is needed in `name"x"` or `ports[80]`. No `=` or `:`
stands between them. Whether a newline may stand between them is an open question. Today the
Kotlin parser accepts one, and reads the value on the next line, while the tree-sitter grammar
refuses it.

In a block head, such as `A & B` or `a.b.C`, a newline may follow an `&`, and may stand nowhere
else.

At the top level, a newline may stand between a body's head and its `{`. The Kotlin parser does
not meet this today in a later body whose head is one bare name. So `a {}` followed by `b` and
`{}` on lines of their own fails with `unexpected 'b'; expected end of input`. The `TODO` in
`ParserImpl.parseFile`, in `libs/data`, marks the work. At a value position, no newline stands
between the head of a typed record and its `{`.

Top-level bodies follow one another, with or without newlines between them. A comma between two of
them is an error.

Where a `///` doc comment may stand among the items is in `docs/specs/xdl-doc-comments.md` §3.

## Primitive Types

The following primitive types are available: `Bool`, `Int`, `Float`, `String` and `Symbol`.

```schema
root PrimitiveTypes {
  primitives {
    bool: Bool
    int: Int
    float: Float
    string: String
    symbol: Symbol
  }
}
```

Which can be instantiated in the configuration language like so:

```configuration
primitives {
  bool true
  int 42
  float 1.0
  string "a single line string"
  symbol :libs.groovy.api
}
```

Note that **the order in which the properties are declared is not relevant**.

An `Int` is not widened to a `Float`. A `Float` literal has a decimal point, as in `1.0`, and `float 1` is a type mismatch. A schema default such as `x: Float = 1` is an error too.

### Symbol

A bare, unquoted name literal, `:name`, where the payload is an identifier extended with `.` and `-`, e.g., `:info`, `:a-very-long-symbol`, `:libs.groovy.api`. It carries no quotes and no escapes; the text after the colon is the value. A String-backed primitive whose separate type identity exists so schemas can constrain names to a fixed set and unions can distinguish a name from arbitrary text.

*What it's good for*:

- a name drawn from a closed, known vocabulary rather than free text. The canonical `enum` idiom is a `Symbol` refinement, e.g., `type LogLevel = Symbol where it in [:trace, :debug, :info, :warn, :error]`;

- an external, symbolic reference: and why `type DependencyNotation = String | Symbol` is a useful union: structural inference can tell "a catalog reference" from "an arbitrary string" purely by which literal form was written.

### Raw Strings

A `String` literal can be written in raw form as `r"..."` — no escape processing, backslashes are literal, embedded newlines allowed. Useful for regexes and Windows paths where escapes would otherwise pile up.

```schema
root Patterns {
  patterns {
    semver: String
    windowsPath: String
  }
}
```

```configuration
patterns {
  semver r"^\d+\.\d+\.\d+$"
  windowsPath r"C:\Users\Alice\.config"
}
```

## List Types

List types can be constructed from any type with the syntax `[ElementType]`:

```schema
root ListTypes {
  lists {
    bools: [Bool]
    ints: [Int]?
    symbols: [Symbol]
    listOfLists: [[Int]]
  }
}
```

Which can be instantiated in the configuration language like so:

```configuration
lists {
  bools [true, false]
  symbols [
    :a-very-long-symbol,
    :a-shorter-one, // The trailing comma is optional. It also tells the formatter to make the list multiline.
  ]
  listOfLists [
    [1, 2, 3],
    [4, 5, 6],
  ]
}
```

## Map Types

Map types are written `[KeyType: ValueType]`. The **value** may be any type; the **key** must be a
primitive (`Bool`, `Int`, `Float`, `String`, `Symbol`) or a refinement of one — a record, list, map
or union key is not supported. Why, and what lifting the limit requires, is in `docs/specs/map-key-types.md`.

```schema
root MapTypes {
  maps {
    stringToString: [String: String]
    intToSymbol: [Int: Symbol]
    stringToListOfInts: [String: [Int]]?
  }
}
```

Which can be instantiated in the configuration language like so:

```configuration
maps {
  stringToString [
    "foo": "bar",
    "bar": "baz",
    // quotes can be omitted from string keys that can be expressed with identifier syntax
    baz: "gazonk", // equivalent to `"baz": "gazonk"`
  ]
  intToSymbol [
    0: :cold,
    50: :warm,
    100: :hot,
  ]
  stringToListOfInts [
    consonant: [1, 3, 5, 6],
    dissonant: [2, 4, 7],
  ]
}
```

The empty-map literal is `[:]`. It is structurally distinct from `[]`, which is the empty-list literal — `[]` and `[:]` are not interchangeable.

A key may be written as any value — a literal of any primitive kind (`true`/`false`, an integer, a float, a quoted string, a symbol), or a bare identifier, which is shorthand for the string of the same spelling. Every position in a map literal accepts the same set, so `[true: "on", false: "off"]` and `[0.5: :half, 1.0: :whole]` are ordinary map literals. Which keys a map actually accepts is the schema's decision: every key must match the declared key type, and today a key type is a primitive or a refinement of one, so writing a record, a list or a nested map as a key reports `type mismatch: expected String, got record` at that key and drops the entry.

Map keys must be unique. A duplicate key triggers an evaluation error and the duplicate entry is dropped from the effective definition. Identifier-key shorthand collides with its quoted form — `[foo: 1, "foo": 2]` is invalid — and two spellings of one number are one key, so `[1.0: "a", 1.00: "b"]` is a duplicate too.

## Record Types

Record types define a set of properties, for example:

```schema
record Pizza {
  name: String
  tags: [Symbol]?
}

root PizzaMenu {
  menu {
    dailySpecial: Pizza
    regulars: [Pizza]
  }
}
```

Which can be instantiated in the configuration language like so:

```configuration
menu {
  dailySpecial {
    name "The Meathead Manifesto"
    tags [:meat_lover, :heavy, :hearty]
  }
  regulars [
    {name "Tiki Terror", tags [:tropical, :pineapple, :sweet]},
    {name "Midnight Truffle Hunt", tags [:earthy, :gourmet, :mushroom]},
    {name "Breakfast Club", tags [:breakfast, :egg, :savory]},
    { // also valid format
      name "The Cheesy Cosmos"
      tags [:cheese_lover, :comfort, :classic]
    },
  ]
}
```

Again, note that just as with roots, **the order in which the properties are declared is not relevant**.

## Type Aliases

A `type` declaration introduces a name for any type expression:

```schema
type Port = Int
type Tags = [Symbol]

root Server {
  server {
    listen: Port
    tags: Tags
  }
}
```

```configuration
server {
  listen 8080
  tags [:web, :http]
}
```

Aliases are most often used to name **union** and **refinement** types, covered next.

## Union Types

Types that represent the union of a set of types can be declared in the following manner:

```schema
type StringOrSymbol = String | Symbol
```

Which can be used in the regular way:

```schema
root UnionTypes {
  unions {
    stringOrSymbol: StringOrSymbol
    withDefault: StringOrSymbol = :default
    optional: StringOrSymbol?
    list: [StringOrSymbol]
    map: [String: StringOrSymbol]
  }
}
```

Which can be instantiated in the configuration language like so:

```configuration
unions {
  stringOrSymbol "definitely a string"
  list [
    "a string",
    :a-symbol,
  ]
  map [
    symbol: :foo,
    string: "bar",
  ]
}
```

Union types compose:

```schema
type StringOrSymbol = String | Symbol

type StringOrSymbolOrInt = StringOrSymbol | Int

root UnionComposition {
  unionsCompose {
    values: [StringOrSymbolOrInt]
  }
}
```

Their composition can be used in the configuration language in the expected way:

```configuration
unionsCompose {
  values [
    4, 2, 42,
    "four", "two", "forty-two",
    :tetra, :bi, :answer-to-the-ultimate-question
  ]
}
```

A union may have **at most one branch per primitive type, one list branch and one map branch**. A refinement type counts as its base primitive, so `Small | Int` (where `type Small = Int where it in 0..10`) and `Small | Tiny` (two refinements over `Int`) are both rejected; `[Int] | [String]` and `[String: Int] | [Symbol: Bool]` are rejected whatever their element types are, and a transparent alias to a container (`type L = [Int]`) counts as that shape. The reasons are in `docs/specs/union-branches.md` §2.1.

A union's **named** branches, records and refinements, must likewise carry **distinct names**. So `type U = a.Rec | b.Rec`, pulling two same-named records out of different packages, is rejected. Several record branches remain entirely normal; what is rejected is two of them with one name. The name of a branch is its address, as `docs/specs/union-branches.md` §2.2 explains.

**A union is a set.** Composing unions (`type U3 = U1 | U2`) flattens them and *merges* a type that both carry, so if `U1` is `R | S` and `U2` is `R | T`, then `U3` is `R | S | T`. One type written twice as direct branches of a single declaration, as in `R | R`, is not merged, and is an error. The merge and its exceptions are in `docs/specs/union-branches.md` §1.

Unions involving record types are valid, and the correct type attribution for a definition in the configuration language can be resolved in two ways:
- By structural inference based on the given properties.
- Explicitly via **typed record definitions**.

### Structural Inference

Consider the following schema:

```schema
root StructuralInference {
  structural {
    what: [What]
  }
}

type What = This | That

record This {
  this: Symbol
}

record That {
  that: String
}
```

Which can be instantiated in the configuration language like so:

```configuration
structural {
  what [
    { this :record },
    { that "bakery just around the corner"}
  ]
}
```

The definition is **valid** since the first list element can be inferred to be a `This` by the unambiguous presence of the `this` property, and the second list element can be inferred to be `That` by the unambiguous presence of the `that` property.

### Typed Record Definition

When there's an ambiguity that cannot be resolved structurally, an explicit typed record definition can be used in the configuration language.

Today the head names the **record itself**, never a transparent alias of it, while a refinement branch is addressed by the name of the alias it is written as. Whether a record branch should be addressed by its alias too is an open question (`docs/specs/union-branches.md` §6).

The head may be written **qualified** (`a.Rec { ... }`), which resolves **absolutely** by qualified name rather than by simple name — the same rule a qualified type reference follows in a schema. A bare head keeps matching by simple name.

Consider the following schema:

```schema
root TypedRecordDefinitions {
  records {
    what: [What]
  }
}

type What = This | That

record This {
  id: Symbol?
  this: Symbol?
}

record That {
  id: Symbol?
  that: String?
}
```

The similarities between `This` and `That` might make structural inference impossible in certain cases, and any ambiguities must be resolved by the user via typed record definitions:

```configuration
records {
  what [
    { this :room },
    { that "jazz club on 52nd street" },
    This { id :day },
    That { id :night },
  ]
}
```

This definition is **valid** because the first list element can be unambiguously identified as a `This`, the second as a `That`, and the third and fourth elements are explicitly typed.

If the type discriminators were not present in the third or fourth list elements, the definition would be **invalid** since it would be impossible to infer their exact types given both `This` and `That` declare an `id` property.

Note that **ambiguities in union types are not recommended** as they make for more verbose definitions and can lead to confusion.

Typed-record syntax selects a branch of a union. At a position typed by a record rather than by a union, such as a property `home: Address`, writing `home Address { ... }` is an error (`expected Address; got 'Address {...}'`). The only head accepted there names a [preset](#presets-defaults-by-name) of that record, and invokes it.

## Refinement Types

A refinement type is a type alias that constrains a primitive base type with a predicate. Values failing the predicate produce an evaluation error.

```schema
type Port = Int where it in 1..65535
type NonEmpty = String where length > 0
type LogLevel = Symbol where it in [:trace, :debug, :info, :warn, :error]
type SemVer = String where it matches r"^\d+\.\d+\.\d+$"

root Server {
  server {
    port: Port
    name: NonEmpty
    level: LogLevel = :info
    version: SemVer
  }
}
```

```configuration
server {
  port 8080
  name "api"
  level :debug
  version "1.2.3"
}
```

Predicates can use:

- comparison operators: `==`, `!=`, `<`, `<=`, `>`, `>=`
- range membership: `it in lo..hi` (inclusive on both ends)
- set membership: `it in [v1, v2, …]`
- string length: `length <op> N` or `length in lo..hi`
- regex match: `it matches "..."` (raw strings work too: `it matches r"..."`)

The base type must resolve to a primitive (`Bool`, `Int`, `Float`, `String`, `Symbol`). It cannot be another refinement: `type Low = Port where it < 1024` is an error.

A `matches` predicate matches the whole string, as if the pattern were anchored at both ends. A string longer than 8,192 characters fails it. A pattern such as `(a+)+`, whose match can take exponential time, is rejected when the schema is built. The details, and the patterns that the check misses today, are in `docs/specs/schema-registry.md` §6.

## Documentation

Every single aspect of a schema can be documented via **triple-bar line comments** with Markdown syntax:

```schema

/// Defines a root for foos.
/// Example:
/// ```
/// foo {
///   bar {
///     baz 42
///   }
/// }
/// ```
root FooRoot {
  foo {
    /// Defines the bar for this foo.
    bar: Bar
  }
}

/// Part of a [FooRoot].
record Bar {
  /// Now that's a mysterious thing.
  /// Carefully choose your kind of baz.
  baz: BazNotation
}

/// Choose between an external baz, a builtin baz
/// or a baz of a given power.
type BazNotation =
   /// A reference to a baz in the format "baz-kind:baz-version".
   String |
   /// A symbol representing a builtin baz.
   Symbol |
   /// Pick any baz with the given power or more.
   Int
```

A bracketed name inside a `///` doc is a **doc reference**, not just text: `[FooRoot]` above
names that root, `[Decl.prop]` names a property (a bare `[prop]` does the same from inside the
declaring scope), `[Union.Branch]` a named union branch and `[Union.[]]` / `[Union.[:]]` its list /
map branch — which carry no name, so their shape is their address. `[display text][Name]` keeps
the author's own words. A root or extension is reachable by its block name under an explicit kind
prefix, `[root:javaLib]` / `[extension:hotReload]`. Names resolve like any other name in the
document — own package first, then imports — so the editor navigates to the target and the
generated Java facade carries a real javadoc link. Docs never fail a build: a name that resolves to
nothing, or to two things, is a warning and renders as the literal text that was written. The full
rules are in `docs/specs/xdls-doc-references.md`.

The configuration language has `///` doc comments too, with the rules of
`docs/specs/xdl-doc-comments.md`. In both languages, an evaluation is never changed by a doc comment. It is
carried in the AST, shown by tools and ignored by evaluation, so two contributions that differ only in
their docs are not in conflict.

## Examples

### Gradle Version Catalogs

Here's what a schema for Gradle version catalogs could look like:

```schema
root VersionCatalog {
  versionCatalog {
    versions: [String: VersionNotation]?
    libraries: [String: LibraryNotation]?
    bundles: [String: [String]]?
    plugins: [String: PluginNotation]?
  }
}

type PluginNotation =
  /// "id:version"
  String |
  Plugin

record Plugin {
  id: String
  version: VersionNotation?
}

type LibraryNotation =
  /// "group:name:version"
  String |
  Library

record Library {
  group: String
  name: String
  version: VersionNotation
}

type VersionNotation =
  /// A version number.
  String |
  /// A reference to a version declared in the file.
  VersionRef |
  /// Rich version constraints.
  VersionConstraints

record VersionRef {
  ref: String
}

record VersionConstraints {
  strictly: String
  prefer: String
}
```

Which could be instantiated in the configuration language like so:

```configuration
versionCatalog {
  versions [
    groovy: "3.0.9",
  ]

  libraries [
    acme1: "com.acme:lib:1.0",
    groovy-core: {
      group "org.codehaus.groovy"
      name "groovy"
      version { ref "groovy" }
    },
    groovy-json: {
      group "org.codehaus.groovy"
      name "groovy-json"
      version { ref "groovy" }
    },
    groovy-nio: {
      group "org.codehaus.groovy"
      name "groovy-nio"
      version { ref "groovy" }
    },
    commons-lang3: {
      group "org.apache.commons"
      name "commons-lang3"
      version {
        strictly "[3.8, 4.0["
        prefer "3.9"
      }
    },
  ]

  plugins [
    simple: "org.example:1.0",
    acme: { id "org.acme.plugin" },
    versioned: { id "org.versioned" version "1.0" }
  ]

  bundles [
    groovy: ["groovy-core", "groovy-json", "groovy-nio"]
  ]
}
```

### Java Library With Dependencies

Schema:

```schema
  root JavaLibrary {
    javaLib {
      javaVersion: Int
      dependencies: Dependencies
    }
  }

  record Dependencies {
    api: [DependencyNotation]?
    implementation: [DependencyNotation]?
  }

  type DependencyNotation =
    DependencyReference |
    /// A rich dependency declaration.
    Dependency |

  type DependencyReference =
    /// A version catalog reference such as :libs.gradle.tooling.api or a project reference such as :projects.core.
    Symbol |
    /// A GAV coordinate such as "org.gradle:tooling-api:9.5.0".
    String | // Trailing bar is valid but optional

  record Dependency {
    on: DependencyReference
    transitive: Bool = true
    because: String?
    excludes: [String]?
  }
```

Example of a valid definition based on that schema:

```configuration
javaLib {

  javaVersion 8

  dependencies {
    implementation [
      :libs.gradle.tooling.api,
      :libs.gradle.declarative.dsl.tooling.models,
      {
        on :projects.core
        transitive false
        because "reasons"
        excludes ["g:", "g:n", ":n"]
      },
    ]
  }
}
```

## Extensibility

An important consideration for XDL is **extensibility**.

How to not only enable but, more importantly, help users and coding agents to compose different pieces of configuration data meant for distinct pieces of software, potentially developed and distributed separately, into a single coherent whole?

And, by the same token, how to enable engineers to precisely declare how their configuration roots should be composed together coherently?

Enter **extensions**, **traits** and **packages**.

### Extensions

An **extension** is similar to a **root** in also being a blueprint for a definition that is meant to be instantiated with data.

However, while a **root** defines the blueprint for a top-level definition, an **extension** defines the blueprint for a fragment that can be spliced into some existing definition that is found to satisfy all of its constraints.

An extension is a structural element on a par with a root: it declares a body, that body can be targeted by other extensions, and it is named and resolved like every other declaration. So extensions splice into roots, into records, and into *each other*.

Let's revisit the `javaLib` example and see how `javaLib.dependencies` could be implemented as an **extension** instead of a direct property of `javaLib`:

```schema
root JavaLibrary {
  javaLib {
    javaVersion: Int
  }
}

extension Dependencies for JavaLibrary {
  dependencies {
    api: [DependencyNotation]?
    implementation: [DependencyNotation]?
  }
}

/// Simplified dependency notation.
type DependencyNotation = String | Symbol
```

Which could be instantiated in the configuration language like so:

```configuration
javaLib {
  javaVersion 9
  dependencies {
    api [
      :projects.api
    ]
  }
}
```

This definition is valid because `dependencies` is declared as an extension for **JavaLibrary**, which matches the type of its immediate enclosing definition. Extensions are always optional. An extension available to a definition but not included in it is said to be **inactive** in that definition.

At first, it might seem we don't gain any new capability by allowing extensions. After all, as the example demonstrates, we were able to achieve the same effect with just properties and record types.

We need a way for an extension to target multiple roots. Enter **traits**.

### Traits

A **trait** is a capability contract shared by roots, records, and extensions. It defines the specific properties or behaviors that a type must expose to become eligible for certain extensions. A `with <Trait>` clause means one thing, wherever it is written: **this body carries that trait** — the trait's properties merge into the body, and any extension targeting the trait finds the body through it.

Carrying a trait is not what makes a body extensible — every root, record and extension body is extensible by default (see [Nested Extensibility](#nested-extensibility)). A trait is how a body *names a capability*, so that an extension can target a whole family of bodies at once instead of naming each one.

```schema
root JavaLibrary with JavaComponent {
  javaLib {
  }
}

root JavaApplication with JavaComponent {
  javaApp {
    mainClassName: String
  }
}

trait JavaComponent {
  javaVersion: Int
}

extension Dependencies for JavaComponent {
  dependencies {
    api: [DependencyNotation]?
    implementation: [DependencyNotation]?
  }
}

/// Simplified dependency notation.
type DependencyNotation = String | Symbol
```

Now that the **Dependencies** extension is applicable to both **JavaLibrary** and **JavaApplication** definitions via the **JavaComponent** trait, the following definition becomes valid:

```configuration
javaApp {
  mainClassName "my.App"
  javaVersion 17
  dependencies {
    implementation [
      :projects.core
    ]
  }
}
```

An extension can be constrained to an **intersection** of traits. Consider the following `HotReloadable` extension in the context of our previous schema:

```schema
extension HotReloadExtension for JavaComponent & HotReloadable {
  hotReload {
    /// How long to wait after a change has been detected
    /// before the component is hot-reloaded?
    reloadDelayMs: Int = 0
  }
}

trait HotReloadable
```

Because neither **JavaApplication** nor **JavaLibrary** include the `HotReloadable` trait, the following definitions are invalid:

```configuration
javaLib {
  hotReload { // ERROR: `JavaLibrary` root does not include `HotReloadable` trait required by `HotReloadExtension`.
  } 
  // ... other properties ...
}
```

```configuration
javaApp {
  hotReload { // ERROR: `JavaApplication` root does not include `HotReloadable` trait required by `HotReloadExtension`.
  }
  // ... other properties ...
}
```

For a valid example, consider the following additional schema:

```schema
root WebApp with JavaComponent & HotReloadable {
  webApp {
    port: Int = 8080
  }
}
```

Which would then allow for the following **valid** definition in the configuration language:

```configuration
webApp {
  javaVersion 17
  hotReload {
    reloadDelayMs 200 // wait 200ms before reloading to debounce changes
  }
}
```

### Trait Intersections

A trait clause can require an **intersection** of traits with `&`. The owner must satisfy every trait listed.

```schema
trait Persistent
trait Versioned

root Repository with Persistent & Versioned {
  repo {
    storage: String
    schemaVersion: Int
  }
}

extension Migrate for Persistent & Versioned {
  migrate {
    from: Int
    to: Int
  }
}
```

```configuration
repo {
  storage "/var/data"
  schemaVersion 3
  migrate {
    from 2
    to 3
  }
}
```

Both `with` (on roots, records, extensions) and `for` (on extensions) accept intersections. In a `for` clause the two halves read differently: named bodies are **alternatives** (a body is one declaration, so `for Dependencies & Snapshots` means *either* of them), while traits are **constraints** on whichever alternative matched, so `for JavaLibrary & HotReloadable` applies to `JavaLibrary` only while `JavaLibrary` carries `HotReloadable`. The rule and its reason are in `docs/specs/extension-targets.md` §2.3.

### Nested Extensibility

Extensions don't have to attach at the top level. **Roots, records and extensions are all extensible bodies by default** — an extension can splice into a root's root block, into every instance of a record however deeply that record sits, and into another extension's block. The schema designer still chooses where extensibility lives, but by *withdrawing* a body with the `closed` modifier rather than by opting each one in.

The clause order across all declarations is uniform: the declaration name comes first, then an optional `with <Trait>` clause (the traits this body carries), and for extensions an additional `for <Target>` clause (where the extension splices in):

```schema
root T with U { ... }
record R with U { ... }
extension E with U for T { ... }
```

A `for` target is a **trait** (every body carrying it), a **root** (that root body), an **extension** (that extension's body, wherever it is active) or a **record** (every instance of it, wherever it sits — list element, map value, union branch). A type alias is the one thing it cannot be: `extension E for MyAlias` fails the schema build with `'MyAlias' is a type alias and cannot be an extension target` — name the declaration the alias points at. The two clauses are independent, and intersections can appear in either. The targets are specified in `docs/specs/extension-targets.md` §2.

**Extending a record.** Consider [Gradle's version catalogs](#gradle-version-catalogs) from the Examples section. To let an audit plugin attach SBOM metadata to every library entry, the plugin's extension names the `Library` record:

```schema
record Library {
  group: String
  name: String
  version: VersionNotation
}

/// SBOM metadata contributed by the audit plugin.
extension Sbom for Library {
  sbom {
    license: String?
    sourceUrl: String?
  }
}
```

The extension splices a `sbom { ... }` block name-block into every `Library` instance, no matter how deeply it sits in a configuration:

```configuration
versionCatalog {
  libraries [
    acme1: "com.acme:lib:1.0",
    groovy-core: {
      group "org.codehaus.groovy"
      name "groovy"
      version { ref "groovy" }
      sbom {
        license "Apache-2.0"
        sourceUrl "https://github.com/apache/groovy"
      }
    },
  ]
}
```

Naming the record reaches exactly that one record. When an extension should reach a whole *family* of records — every kind of entry a catalog accepts, say — the family names its shared capability with a trait, and the extension targets the trait instead:

```schema
trait CatalogEntry

record Library with CatalogEntry {
  group: String
  name: String
  version: VersionNotation
}

record Plugin with CatalogEntry {
  id: String
  version: VersionNotation?
}

extension Sbom for CatalogEntry {
  sbom {
    license: String?
    sourceUrl: String?
  }
}
```

**Extending an extension.** An extension's block is a body like any other, so another extension can splice into it. If a snapshot-repository plugin wants to contribute inside the `dependencies` block, it targets the `Dependencies` extension by name:

```schema
extension Dependencies for JavaComponent {
  dependencies {
    api: [DependencyNotation]?
    implementation: [DependencyNotation]?
  }
}

extension Snapshots for Dependencies {
  snapshots {
    repo: String
  }
}
```

A configuration can now include a `snapshots` block inside `dependencies`, even though `Dependencies` and `Snapshots` were authored independently:

```configuration
javaLib {
  javaVersion 17
  dependencies {
    implementation [:projects.core]
    snapshots {
      repo "https://snapshots.example.com/"
    }
  }
}
```

And again, a trait generalizes it: if several blocks declare artifacts, each says so with a trait and one extension reaches them all.

```schema
trait HasArtifacts

extension Dependencies with HasArtifacts for JavaComponent {
  dependencies {
    api: [DependencyNotation]?
    implementation: [DependencyNotation]?
  }
}

extension Snapshots for HasArtifacts {
  snapshots {
    repo: String
  }
}
```

**Targeting a body by name, or by trait.** Naming the body is the precise form: it reaches that one declaration and needs nothing from its author beyond leaving the body open. Naming a trait is the open-ended form: it reaches every body carrying the trait, including ones written later, which is how an ecosystem invites contributions it cannot enumerate. Both are resolved when the schema registry is built, so both report an unknown, ambiguous, aliased or closed target right at the `for` clause.

A target may point anywhere a body is declared, including back at the extension itself: `extension E for E` is legal, and so is a pair of extensions targeting each other. The nesting that results is written by the configuration, one block at a time, so it is always finite (`docs/specs/extension-targets.md` §2.4).

**Closing a body.** The `closed` modifier withdraws a body from extension — it is how a declaration opts *out* of the default. Spelled before the declaration keyword (after any `///` run), it applies to a root, a record, an extension or a trait.

```schema
trait Auditable

/// The build's root manifest — its shape is fixed.
closed root Manifest with Auditable {
  manifest {
    name: String
  }
}

extension Notes for Auditable {
  notes {
    text: String
  }
}
```

No extension applies to a closed body, so `Notes` never splices into `manifest { }` even though
`Manifest` carries the trait it targets — a configuration with `notes { … }` written there gets
`unknown property 'notes'; extension 'Notes' cannot be activated on closed root 'Manifest'`.
Nothing warns in the schema: an extension with no body left to splice into is as quiet as one
whose target trait nobody carries.

Naming a closed declaration as a target is refused outright, at the reference — so writing that
same extension `for Manifest` instead does not compose, it fails the schema build:

```schema
extension Notes for Manifest {   // 'Manifest' is closed and cannot be extended
  notes {
    text: String
  }
}
```

A **closed trait** is not an extension target at all — `extension E for Auditable` with
`closed trait Auditable` reports `'Auditable' is closed and cannot be an extension target` — while
every type that carries the trait is untouched.

`closed` takes nothing else away. A closed declaration still merges in its `with`-clause traits'
properties, still carries those traits, and still receives trait-headed
[defaults rules](#composable-defaults); its own body evaluates exactly as an open one does. And
closedness is per **body**, never deep: closing a root says nothing about the records it uses
as property types, each of which decides for itself.

Because a `for` clause is resolved at schema-build time, closing a declaration that other schemas
already extend breaks them — deliberately, and at their `for` target rather than silently at
runtime. The rules of `closed` are in `docs/specs/extension-targets.md` §4.

**Scoping.** Two scoping rules carry over from root-level extensions, but they apply *per extensible body instance* rather than globally — and that population is now every non-closed root, record and extension body, so both rules can surface inside an extension's block or a record just as they do under a root:

- The block names of the extensions applicable to an extensible body must not collide with that body's properties, those its traits merge in included. Two applicable extensions that share a block name cannot be activated in that body (`docs/specs/extension-targets.md` §3.4).
- The same block name may legitimately mean different things in different enclosing bodies — a collision is local to each body's applicable-extensions set, not global to the schema.

**Structural inference.** Because extensions can contribute block names that are not declared on the record itself, structural inference for union types widens accordingly: a record matches a value if the value's declared properties match the record's *and* any additional block names belong to the record's applicable extensions. In the SBOM example above, `LibraryNotation = String | Library` continues to resolve correctly even when a `Library` value carries a plugin-contributed `sbom` block — the `sbom` block name doesn't disqualify the structural match because `sbom` is an extension applicable to `Library`. The keys that a record branch accepts are in `docs/specs/extension-targets.md` §3.6.

### Packages

The use of packages as an identification and namespacing mechanism ensures that we can define reusable and non-conflicting roots and extensions across libraries or applications.

Let's revisit the `javaLib.dependencies` example one more time and reimagine `dependencies` as a capability contributed by a separate module. In this scenario, the `JavaLibrary` root is defined in a schema bundled with one module while the `Dependencies` extension is defined in a different schema bundled with a different module; the exact distribution and assembly mechanism is not relevant.

The `JavaLibrary` root schema shipped in module `core` could be something like:

```schema
package org.gradle.jvm.dsl

root JavaLibrary with JavaComponent {
  javaLib {
  }
}

trait JavaComponent {
  javaVersion: Int
}
```

And the `Dependencies` extension schema shipped in module `dependency-management` could be something like:

```schema
package org.gradle.jvm.dependencies.dsl

import org.gradle.jvm.dsl // Bring the schema declarations into scope

extension Dependencies for JavaComponent {
  dependencies {
    api: [DependencyNotation]?
    implementation: [DependencyNotation]?
  }
}

/// Simplified dependency notation.
type DependencyNotation = String | Symbol
```

With the `import`, `JavaComponent` can be written in the second schema rather than `org.gradle.jvm.dsl.JavaComponent`. A name in a schema resolves as follows:

- A qualified name, such as `org.gradle.jvm.dsl.JavaComponent`, names the declaration of that qualified name, imported or not.
- A simple name, such as `JavaComponent`, names the declaration of that name in the schema's own package. Otherwise it names the declaration of that name in an imported package. When two imported packages declare it, the name is ambiguous, which is an error.

Declarations of every kind share one namespace in a package. So a trait `Foo` of the schema's own package hides an imported record `Foo`, and a property typed `Foo` is then an error (`'Foo' is a trait and cannot be used as a property type`). A schema with no `package` declaration is in the empty package, which every such schema shares. No import can name it, so its declarations are reached only from a schema in no package. An import must name a package that a schema of the environment declares, and importing a package twice is a warning.

Given these two schemas are present in the validation environment, the following definition is **valid**:

```configuration
javaLib {
  javaVersion 9
  dependencies {
    implementation [
      "com.acme:core:1.0",
      :projects.core
    ]
  }
}
```

Notice that imports are unnecessary in the configuration language. The right root can be selected from the validation environment based on the top-level element in the definition.

A block name is not a qualified name, so two packages may each declare a root with the same one. Suppose a `jvm-extras` module ships a second `javaLib`:

```schema
package org.acme.jvm

root AcmeJavaLibrary {
  javaLib {
    shading: Bool?
  }
}
```

Both roots stay fully usable, but the bare name `javaLib` no longer tells them apart. The schema build warns at each declaration, and a definition headed by the bare name is an error that names every root declaring it and how to reach each:

```
ambiguous block name 'javaLib': 'org.acme.jvm.AcmeJavaLibrary' (at …) and 'org.gradle.jvm.dsl.JavaLibrary' (at …) both declare this block name; qualify it as 'org.acme.jvm.javaLib' or 'org.gradle.jvm.dsl.javaLib'
```

The fix is to write the top-level element **qualified** by the package that declares the root, which picks exactly one:

```configuration
org.gradle.jvm.dsl.javaLib {
  javaVersion 9
}
```

The qualified form is accepted whether the block name is shared or not, unless two roots of one package declare it. It names a block name, never a type name: `org.gradle.jvm.dsl.JavaLibrary { … }` at the top level is an error suggesting `org.gradle.jvm.dsl.javaLib`. Only a package can separate roots this way. Roots sharing a block name within one package, or all outside any package, can only be told apart by renaming every one of them but one. A root outside any package that shares its block name with a root of a package can only be reached by renaming it. The rules and the messages are in `docs/specs/root-block-names.md`.

## Composable Defaults

The schema-declared [default value](#default-value) pins a single fallback into a property declaration. Real ecosystems need more than one voice: a build's settings, and each plugin it applies, want to contribute defaults independently — a plugin might add `-server` to a JVM argument list, the settings file might pin a toolchain version, and the project's own configuration then layers on top. XDL expresses this with **composable defaults**: a stream of **defaults rules**, drawn from one or more sources, that compose into the effective definition alongside the schema defaults and the configuration itself, every value carrying the **provenance** of the layer that supplied it.

### The `[default]` Property And Defaults Rules

A root opts into carrying defaults by declaring a property of the builtin **`[default]`** type — a typed list whose elements are **defaults rules**:

```schema
trait Publishable {
  publishJavadoc: Bool?
}

root Library with Publishable {
  library {
    name: String
    javaVersion: Int = 8
    tags: [String]?
  }
}

root Workspace {
  workspace {
    defaults: [default]?
  }
}
```

Each rule reads like a definition body headed by a **target**. The target names what the rule applies to, written exactly as you would name that thing elsewhere — a root by its block name, a `trait` or `record` by its name, or a trait **intersection** `A & B` (there is no `default` keyword; the head is just a scope expression):

```configuration
workspace {
  defaults [
    library { javaVersion 17 }             // the `library` root's block name
    Publishable { publishJavadoc true }    // every definition carrying the `Publishable` trait
  ]
}
```

A target may also be written **qualified** — `pkg.Name`, at any depth — when its bare name would be ambiguous. A qualified name resolves **absolutely**, exactly as a qualified type reference does in a schema, so it names one declaration and never widens. The schema above declares no package, so nothing in it has a qualified spelling; assuming, say, that it opened with `package tools`:

```configuration
workspace {
  defaults [
    tools.Publishable { publishJavadoc true }   // not the `Publishable` some other package declares
  ]
}
```

Every component of a compound head may be qualified independently (`a.Testable & b.Publishable { … }`), and the same spelling is legal at every block head — a typed record at value position included. A qualified rule target always names a **declared** name: a root's block name is written bare (`library`), and qualified it is spelled by its type name (`tools.Library`). The top-level element is the one head that reads a qualified *block name* instead (see [Packages](#packages)), so the two spellings do not cross: `tools.library` as a rule target is an error suggesting `tools.Library`, and `tools.Library` at the top level is one suggesting `tools.library`.

A block name that two roots share, which a definition must write qualified at the top level, is ambiguous as a bare rule target too; qualify the target by the root's declared name.

A rule's body assigns the same properties the target's own definitions accept, and those assignments become defaults for every matching definition. Because `Library` carries `Publishable`, a bare `library` configuration inherits both rules:

```configuration
library {
  name "app"
}
```

The **effective definition** layers the two user defaults over the schema, and each value records where it came from:

```
library (root Library)
  name: String = "app" (config)
  javaVersion: Int = 17 (settings default for root library)
  publishJavadoc: Bool = true (settings default for trait Publishable)
```

Two rules constrain where defaults may live. A `[default]`-typed property may only be declared on a **root** — directly or through a trait it carries — and a rule's own body may **not** assign a `[default]`-typed property: there are no defaults about defaults.

### Composing Lists And Maps

When a rule targets a `[T]` list or a `[K: V]` map property, its contribution does not simply replace what other layers supplied — it **composes**. Six operations make up the algebra, chosen by the shape of the property's block inside a rule.

For lists the ops are `seed`, `prepend`, `append`, `remove`, `reset`, and `restrict`:

```configuration
workspace {
  defaults [
    library {
      tags { seed ["core"] prepend ["base"] append ["audit"] }
    }
  ]
}
```

For maps they are `seed`, `put` (the map analogue of `prepend`/`append`), `remove`, `reset`, and `restrict` — assuming, say, a `versions: [String: String]?` property:

```configuration
workspace {
  defaults [
    catalog {
      versions { put [groovy: "4.0", junit: "5.10"] }
    }
  ]
}
```

The operations behave as follows:

- **`seed`** — sets the value at this layer but seals **nothing**, so contributions from layers below *and* above still compose around it. A bare literal (`tags ["core"]`, `versions [groovy: "4.0"]`) desugars to `seed`; it may also be written explicitly. Among competing seeds the highest-priority one wins. `[]` / `[:]` seed an *empty* value — not "no value" and not "empty the list".
- **`prepend` / `append`** (lists) and **`put`** (maps) — **sticky** additions: they survive composition across layers and are removed only by a matching `remove` or sealed away by a `reset`/`restrict`. A higher-priority `prepend` lands frontmost, a higher-priority `append` backmost; disjoint map keys never contend.
- **`remove`** — drops elements or keys that match its payload **and were contributed by a strictly lower layer**. It is *directional*: a `remove` never reaches its own layer or above.
- **`reset E`** — a **floor**: the value is exactly `E` at this layer and everything **below** is discarded, while higher layers still compose. `reset` seals *below*.
- **`restrict E`** — a **lock**: the value is exactly `E` at this layer and everything **above** is forbidden, while lower layers still compose. `restrict` seals *above*. `reset` and `restrict` are exact duals across the priority axis.

Named this way, the three sealing behaviors line up cleanly: `seed` seals nothing, `reset` seals below, `restrict` seals above.

A composed container renders in the effective definition with `(composed)` provenance and a per-element origin, so you can read off which layer contributed each item:

```
tags: [String] (composed)
  [0]: "base" (config)
  [1]: "audit" (plugin-a, plugin)
```

### Cross-Source Composition

Defaults rules come from more than one source — the plugins a build applies, the settings file, the project, and the configuration itself. These sources form a fixed precedence ladder of **layers** — `schema ‹ plugin ‹ settings ‹ project ‹ init ‹ config`, a higher layer dominating the ones below it — and the six-op algebra folds every layer's contribution in that order. The **configuration always sits at the top**, so a value written directly in a config is the last word; a config `reset` even dissolves a conflict among the layers beneath it without having to inspect them.

Within a single layer, two plugins can each contribute to the same property. If one plugin **depends on** the other, that dependency is an **authority** edge and the dependent plugin's default wins cleanly. But if two plugins are **incomparable** — neither depends on the other — and their contributions are order-sensitive and disagree (two different `seed`s, two `prepend`s whose relative order is undetermined, two competing `restrict` locks), the cell is a **conflict**. A conflict surfaces as a warning where the sources are assembled plus a located error at each use site. It is dissolved by any of: an authority edge between the two plugins, a higher-priority `reset`, or switching one side to the opposite plane (`prepend` vs `append`). A configuration value that is not a `reset` dissolves no conflict of a list or map cell. Contributions that *agree* never conflict, and cross-plane operations — a `prepend` against an `append`, a directional `remove`, disjoint map keys — always commute.

### Record And Extension Deep-Merge

Rules that target **record**- and **extension**-typed properties **deep-merge** rather than replace. Each contributor writes only the leaves it cares about, and the leaves union pointwise: two sources filling different fields of the same record both survive, and a config body merges *into* the composed default instead of shadowing it. Container leaves inside a merged record compose by the six-op algebra above; an extension body additionally **activates** the extension — any rule writing into an extension turns it on. For a `[K: Record]` map, values at the same key deep-merge per key — and per **leaf**: two incomparable sources filling different fields of the same key's record both survive, and a conflict on one field poisons only that field while its agreeing siblings still compose.

Consider a service root with a nested `Resources` record and a `jvm` extension, where a plugin and the settings file each supply defaults and the project configuration adds its own:

```schema
trait Jvmable {
  placeholder: Bool?
}

record Resources {
  cpu: Int = 1
  memory: Int = 512
}

root Service with Jvmable {
  service {
    name: String
    resources: Resources
  }
}

extension jvm for Jvmable {
  jvm {
    args: [String]?
    toolchain: Int = 17
  }
}
```

The plugin defaults `resources.memory` and `jvm.toolchain` and appends `-server`; the settings file appends `-Xmx4g`; the configuration sets `resources.cpu` and appends `-Xlog:gc`. Nothing shadows anything — the record leaves merge, the extension activates, and the argument list composes across all three layers:

```
service (root Service)
  name: String = "web" (config)
  resources: Resources (config)
    cpu: Int = 2 (config)
    memory: Int = 1024 (plugin default for root service)
  jvm (extension jvm)
    args: [String] (composed)
      [0]: "-server" (com.acme.jvm, plugin)
      [1]: "-Xmx4g" (settings.gradle.xdl, settings)
      [2]: "-Xlog:gc" (config)
    toolchain: Int = 21 (plugin default for root service)
```

### Presets: Defaults By Name

An ambient defaults rule applies to every matching definition, always. A **preset** is the
opt-in twin: a defaults rule bound to a *name*, dormant until a configuration invokes it.
Where `[default]` declares the ambient stream, its map form **`[String: default]`** declares
the preset table:

```schema
root Workspace {
  workspace {
    defaults: [default]?
    presets: [String: default]?
  }
}
```

Each entry is an ordinary rule — the same targets, the same bodies — keyed by the name that
will invoke it:

```configuration
workspace {
  presets [
    java17Lib: library { javaVersion 17  publishJavadoc true },
  ]
}
```

Invoking a preset means writing its name where the target's own head would go: a
root-headed preset stands in for the root at top level, a record-headed one at value
position, an extension-headed one at activation position (invoking it also activates the
extension). Schema names always win, so a preset can never shadow a real root, record, or
extension.

```configuration
java17Lib {
  name "app"
}
```

This is a `library` definition — same schema, same validation — with the preset's bundle
layered onto **this definition only**; a sibling written `library { … }` is untouched. The
bundle composes by the same rules as every other default, entering at the invoking document's
own level: it overrides ambient defaults from that level and below, yields to strictly higher
ones, and anything assigned in the invocation body wins outright. Provenance names the preset:

```
library (root Library)
  name: String = "app" (config)
  javaVersion: Int = 17 (settings preset 'java17Lib' for root library)
  publishJavadoc: Bool = true (settings preset 'java17Lib' for root library)
```

Presets come from every source ambient defaults do — a plugin can ship a table of presets its
consumers invoke by name. Presets also build on each other: a rule's body may invoke another
preset exactly as a configuration would, so a bundle reuses a building block instead of
duplicating it. References resolve once, when the build's sources compose — invoking a chained
bundle costs no more than a flat one — and a value that arrives through a reference keeps the
referenced preset's name in its provenance. Redefine a building block at a higher source and
every bundle referencing it follows automatically; same-name contributions across sources
merge by the cross-source rules above; a reference cycle is a compose-time error, named by its
chain.
