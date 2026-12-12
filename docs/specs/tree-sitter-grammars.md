# The tree-sitter grammars and their corpus (spec)

Status: normative, implemented. Each place where a grammar and its parser read a document
differently is stated at the grammar rule (§1.3).

This document specifies how the two tree-sitter grammars of the repository relate to the Kotlin
parsers of the XDL languages, and how the module `:tree-sitter` checks that relation. The grammars
are `tree-sitter/tree-sitter-xdls`, of the schema language, and `tree-sitter/tree-sitter-xdl`, of
the configuration language. The languages are specified in the root `README.md`, and parsed by
`ParserImpl` in `:xdl-schema` and in `:xdl-data`.

The document gives each design decision with its reason, and the alternatives that lost where the
repository records them. Where a declaration, a grammar rule or a step of CI holds a rule, the
document names it and does not restate it. How to build and test the module is in
`tree-sitter/README.md`.

## 1. The role of the grammars

### 1.1 Editor tooling, not validation

A grammar gives an editor the syntax tree of a document, for highlighting, folding, indentation and
a reparse after each edit. The queries of a grammar, under its `queries/`, use the capture names of
nvim-treesitter. The Neovim and Emacs packages under `editors/` load the compiled grammars.

No diagnostic comes from a grammar. The language server reports the errors of a document, from the
Kotlin parsers and from `:xdl-eval`. A grammar has no rule for an error. A document that does not parse
still gets a tree, from the error recovery of tree-sitter, with an `ERROR` or a `MISSING` node in
it.

The alternative is a grammar that rejects every document its Kotlin parser rejects. It was not
taken, since the errors of a document, with their messages and their positions, are those of the
Kotlin parsers. The invalid golden scenarios of `:schema-fixtures` and `:data-fixtures` check them,
and the language server reports them.

### 1.2 The structure of the parser

A grammar gives each valid document a tree with the structure of the AST that its Kotlin parser
builds for the document. The named nodes of the tree, their order and their fields stand for the
nodes of the AST and their parts, as the translators write them (§2). The corpus checks the rule
over the valid golden scenarios (§3).

A grammar may accept a document that the language rejects, since it does not validate (§1.1). For
example, `tree-sitter-xdls` reads a reserved name at a name position, as in `record Int {}`, as an
identifier (`_name` in its `grammar.js`). It also parses an optional property with a default,
`a: Int? = 3`. Neither changes the tree of a valid document. Accepting such a document is not a
deviation, and no `TODO` marks it.

### 1.3 Where a grammar and its parser differ

A grammar and its parser can read a document differently where the language does not reject it.
One of them gives it another tree, or rejects it. Each such difference is stated at the grammar
rule, and is one of two kinds:

- A deviation of one side from a rule that a spec states. A `TODO` marks the work, at the grammar
  rule or in the Kotlin parser, and the spec keeps the rule.
- An open question of the language, where no spec says which reading is the language. No `TODO`
  marks it. Where a spec section states what each side does and the question, the grammar rule
  points at it. An example is a structural keyword after a union's `|` (root `README.md`, "Names
  And Keywords"). Otherwise the grammar rule states them.

This document lists none of the differences.

## 2. What a tree holds

A tree is not an AST. A tree has a node for each keyword and each punctuation token, such as a
`{`. A hidden rule, whose name starts with `_`, has no node, and its children stand in its place
(`XdlsTranslator`). The S-expression of a parse, which a corpus compares, holds the named nodes,
each with the field it fills in its parent (`Sexp` in `:tree-sitter`). The anonymous nodes, such as
a keyword, a `,` or a `{`, are not in it.

Where a tree differs from its AST by design, the translator writes the difference, and the grammar
rule or the translator code that writes it states it. For example, a `///` run is one `DocComment`
in the AST, and a tree has a `doc_comment` node for each of its lines (`doc_comment` in
`tree-sitter/tree-sitter-xdls/grammar.js` and `docCommentLines` in `:tree-sitter`).

Three parts of the repository name the nodes of a grammar:

- its translator, which writes the named nodes and their fields into the corpus;
- its queries, which match named nodes, fields and anonymous nodes;
- the Neovim and Emacs packages under `editors/`. Each reads the queries or has rules of its own
  that match nodes.

A change to the named nodes or the fields of a parse requires the same change in the translator of
the grammar, `XdlsTranslator` or `XdlTranslator`. `tree-sitter test` fails on a corpus block whose
S-expression the grammar no longer gives. It also compiles the queries of the grammar, and fails on
a query that names a node, a field or a token the grammar does not have, or that holds a pattern no
tree of the grammar can match. No test checks that a query that compiles still captures what it is
meant to, or checks a rule of an editor package. Two rules add a syntax and keep the tree of a
document that does not use it, so that no corpus block, query or rule of an editor package written
before them has to change: `closedModifier` in `tree-sitter/tree-sitter-xdls/grammar.js` and
`scope_expr` in `tree-sitter/tree-sitter-xdl/grammar.js`.

## 3. The corpus written from the golden scenarios

### 3.1 The two parts of a corpus

The corpus of a grammar is in its directory, under `test/corpus/`. Most of it is written by
`./gradlew :tree-sitter:run` (`main` in `Main.kt`), into `from-schema-goldens/` and
`from-data-goldens/`. That part has a corpus file for each YAML file of the golden scenarios of
`:schema-fixtures` or `:data-fixtures` that holds a valid scenario. It has a block for each valid
scenario, with its source and the S-expression that the grammar must give for it (`CorpusWriter`).
`XdlsTranslator` and `XdlTranslator` write that S-expression from the AST that the Kotlin parser
builds for the source.

Blocks written by hand, in `handwritten.txt`, add cases. One of them is a case that no translator
writes, a `//` comment beside a `///` run in a schema (see `XdlsTranslator.translate`).

`tree-sitter test` parses the source of each block with the grammar, and compares the S-expressions.
`TreeSitterIntegrationSpec` runs it in the directory of each grammar.

### 3.2 Why the corpus is written from the AST of the golden scenarios

With the corpus, each grammar is checked against its parser over the inputs on which the parser is
tested, and against the reading that the parser gives them. The corpus follows the golden scenarios
as they change. A valid scenario added to a fixture module is a corpus block when the corpus is
written again, with no S-expression written by hand.

Three alternatives lost:

- A corpus written by hand, with a block for each golden scenario. Each scenario would have a second
  expectation, written by hand, to keep in step with the first as the language changes.
- The sources taken from the golden scenarios, with the S-expressions written by hand. A tree
  differs from its AST (§2), so each S-expression would still be written by hand.
- No corpus, with highlighting runs over sample files only. A change to a rule could then change a
  tree with no test to fail.

An invalid scenario has no AST, so no block is written for it (`XdlsScenarioReader` and
`XdlScenarioReader`). Since a grammar does not validate (§1.1), the corpus specifies no tree for an
invalid document.

### 3.3 The committed corpus and its checks

The written corpus is committed in the directory of its grammar, with the hand-written file.
`tree-sitter test` then runs there with only the CLI and a C compiler, and a change to the corpus
is a diff in a review. The output of `run` depends only on the scenarios (`main` in `Main.kt`).

A golden scenario that is added, changed or removed, and a change to a translator, are committed
with the corpus that `run` writes after them. A grammar change is committed with the parser that
`tree-sitter generate` writes from it, under the grammar's `src/` (`tree-sitter/README.md`).

The `tree-sitter` job of `.github/workflows/test.yml` writes the corpus again and runs
`tree-sitter test` against it. It also fails when a committed corpus file differs from what `run`
writes, and when a committed parser differs from what its `grammar.js` generates. Each check is
described at its step of the workflow.
