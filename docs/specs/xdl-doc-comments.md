# Doc comments in the configuration language (spec)

**Status: normative, implemented, with the two deviations and the open question that §3 states.**
The schema language has had `///` doc comments since its beginning; this spec brings them to the
configuration language with the SAME lexical machinery and the same philosophy — a doc comment is
markdown documentation that attaches to the next syntactic item and survives parse → AST → every
tool. The motivating consumer is preset documentation (presets-spec.md's addendum §13 defines
those semantics); the grammar rule defined here is deliberately general and consumer-agnostic.

## 1. Motivation

A preset is a name someone else invokes. Its purpose, applicability, and intended use live in its
author's head unless the language gives them a place:

```configuration
settings {
  presets [
    /// A Java library compiled to Java 21 with checkstyle enabled.
    java21Lib: javaLib { javaVersion 21  checkstyle {} }
  ]
}
```

Both humans and agents consume this through the tooling surfaces (completion documentation,
hover, the effective view) — a name that explains itself at the point of choice. Ambient
`defaults [ … ]` rules have the same need ("why does this rule exist") and get the same mechanism
for free under the uniform attachment rule.

## 2. Lexical surface

`///` at the start of a comment introduces a **doc comment line**. Consecutive doc lines coalesce
into one doc comment, a run, as in the schema language. Both lexers scan a run with
`LiteralScanners.scanDocComment` in `:xdl-text`, and the data lexer emits it as one `DOC_COMMENT`
token. A `//` line comment yields no token. The text of a run is Markdown, as in schemas.

**Compatibility.** Before this spec, the data lexer already scanned `///` runs, and the parser
rejected each one ("doc comments are not allowed in configuration files"). So no document that
parsed then has another meaning now. At the time, the tree-sitter grammar read `///` as a line
comment, and accepted what the Kotlin parser refused. It has a `doc_comment` rule now (§4).

## 3. Attachment (owner ruling: uniform next-item)

A doc comment attaches to the **next syntactic item**, uniformly, wherever items exist — no
position special-casing, no schema knowledge in the parser (the parser stays schema-free):

| position | attaches to |
|---|---|
| before a top-level body | the `NamedBlock` body |
| before a property assignment in a `{ }` body | the `PropertyAssignment` |
| before a map entry in `[ ]` | the `MapEntry` |
| before a list element in `[ ]` | that element's `Value` |

The AST carries `docComment` on each of these positions (the schema AST's `DocComment` shape,
markdown text + range).

A run with no item after it, before a `}`, a `]` or the end of input, is an error with no message
of its own, as in the schema parser. The token after the run fails as the start of the missing
item. In a block, for example, a run before the `}` gives `expected a property name, got '}'`.

At the top level, the data parser does not meet this today. There the end of input after a run
fails with a message that lists the end of input as expected: `unexpected 'end of input'; expected
a body block or end of input` before any body, and `unexpected 'end of input'; expected end of
input` after one. The schema parser reports `expected a top-level declaration`. The `TODO` in
`ParserImpl.parseFile`, in `libs/data`, marks the work.

A run at any other position is a syntax error. At a value position, after a property's name or an
entry's `:`, the data parser reports `unexpected doc comment; doc comments must precede a
top-level body, property, map entry, or list element` (`rejectStrayDocComment`). Elsewhere, such
as between a block head and its `{`, the run gets the error that the construct reports there, as
in `expected '{' after body name`.

Inside `[ ]`, the data parser does not meet the attachment rule today for a run after an element
or an entry on its line, with no comma between them. The list or the map then fails at the run
with `expected ']'`, whatever follows it, a comma included. The same run documents the next
property in a block, and the next element or entry after a comma. The two `TODO`s in
`ParserImpl.parseListOrMap` mark the work.

Two runs before one item, with a blank line or a `//` line between them, are an open question.
Read literally, the rule above attaches both, but the data AST has one `docComment` per item. The
three parsers differ today:

- the data parser rejects the second run, at each of the four positions;
- the schema parser attaches both runs to the item (`collectDocComments`);
- `tree-sitter-xdl` takes the first run as the doc, and reads the second as a line comment.

Whether both runs attach, only the last one, or the document is an error is not decided.

Attachment is syntactic and universal: a doc comment on an ordinary `[String: String]` map entry
or a plain property is legal and inert (carried in the AST, shown by tools that choose to, ignored
by evaluation), as every doc comment is (root `README.md`, "Documentation"). No type-system rule
gates placement: consumers decide what to read, exactly as in the schema language.

## 4. Tooling obligations

- **tree-sitter-xdl** has a `doc_comment` token, one per `///` line, read at the four positions of
  §3. `XdlTranslator` emits one `(doc_comment)` node per line of a run, and the corpus written
  from the golden scenarios holds them.
- **`:xdl-format`** renders a run from the AST, as `///` lines above its item (`XdlPrinter`). Its
  `CommentTracker` reads the `//` comments from the token stream, and leaves out the runs of a
  configuration, so that a run is printed once. `IdempotenceSpec` and `FidelitySpec` run over the
  doc-comment scenarios, and fidelity compares the `docComment` of each node, so a printer that
  drops one fails.
- **`:xdl-data`'s golden scenarios** show an attached run in a `docs:` section of its item, in the AST
  text of `Dumper`. In `:data-fixtures`, `doc-comments.yaml` holds the attachment cases, and
  `errors-syntax.yaml` the errors of a run with no item after it and of a run at a value position.

## 5. Decisions (owner, 2026-07-28)

1. **Uniform next-item attachment** — everywhere items exist, schema-free (rejected: quotation-
   slot-only placement, exactly the position-special grammar this parser has avoided).
2. **Reinterpretation accepted** — `///` stops being an ordinary comment in configuration
   documents; behavior-safe per §2.
3. **Consumer semantics live with consumers** — this spec ends at the AST + tooling obligations;
   what a doc MEANS on a preset entry or defaults rule is presets-spec §13.

## 6. Related documents

- `docs/specs/xdls-doc-references.md` — what a bracketed name inside a `///` doc *means*. This
  spec ends at the lexical surface and attachment; that one gives the markdown a way to name a
  declaration, property or union branch, and defines resolution, the two W-class diagnostics, and
  what the editor and the generated facades do with a resolved reference. Schema-side today; §6
  there is the configuration-side slice this spec's `.xdl` half is waiting on.
- `docs/specs/presets-spec.md` §13 — preset/defaults-rule doc semantics (extraction, the merged-
  name winner rule, LSP surfaces). Note §3 of that spec ("zero grammar change") is amended by
  this feature: the claim holds for the presets milestone as shipped; doc comments are a
  deliberate, separately-specified grammar addition.
