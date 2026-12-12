# data

The model and parser of the configuration language, the `.xdl` sources that instantiate the roots
of a schema. The module holds the AST of a source, the parser that builds it, and the surface
tokenization, for the tools that read a configuration without parsing it. It reads syntax only;
the types, the defaults and the validation are the work of `:xdl-eval` and `:xdl-defaults`. This README is
for a maintainer of the module. The language is specified in the root [`README.md`](../../README.md),
which the comments cite by heading, and its `///` doc comments in
[`docs/specs/xdl-doc-comments.md`](../../docs/specs/xdl-doc-comments.md).

The public surface is `Parser`, `ParseResult`, `lexTokens` and the AST package `xdl.data.ast`; the
lexer, the token kinds and the parser implementation are internal.

Production dependencies: `:xdl-text`, and nothing else but the compile-only `:xdl-annotations` of the
`xdl.published-library` convention; why `:xdl-text` is an `api` dependency is the `Deliberate:` in
`build.gradle.kts`. A change of the `xdl.text` types this module exposes reaches every consumer of
this module. The module has a `jvm` and a `js` target compiled from the same `commonMain` sources.
The module is published as `org.gradle.xdl:xdl-data`, by the `xdl.published-library` convention. The
gradle/gradle build takes it from a Maven repository, like every `org.gradle.xdl`
module.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment, in
`src/commonMain/kotlin/xdl/data/`. The language rules are in the root `README.md`, cited here by
heading.

| Fact | Home |
|---|---|
| The two entry points, and what each is for | `Parser` in `Parser.kt`, `lexTokens` in `PublicLexer.kt` |
| The result of a parse, and why an invalid one holds one error | `ParseResult` |
| The parser, one instance per parse, which stops at the first error | `ParserImpl` |
| The AST and the span of a node | `ConfigNode` in `ast/Nodes.kt`; `Located` in `:xdl-text` |
| Which node holds a `///` run, and where the run lies against the range of that node | `DocComment`, `Value`, `PropertyAssignment` and `MapEntry` |
| A block with a head, a top-level body or a typed record, and why it has no `name` accessor | `NamedBlock` |
| The two readings of a head of one component, bare or qualified | `NamedBlock.simpleName` and `NamedBlock.soleName` |
| A component of a head, and the spelling of a whole head | `QualifiedName`, and `headText` in `ast/Nodes.kt`; `docs/specs/defaults-as-typed-data.md` §3.1 |
| The parse of a block head, and the newlines it admits | `parseHead` and `parseQualifiedName` in `ParserImpl.kt`; `README.md`, "Separators And Newlines" |
| Why a `.` after an identifier opens a block, and the message for a qualified name with no `{` | `opensNamedBlock` and `failDottedValue` in `ParserImpl.kt` |
| The separators, a newline and a comma, in a block, a list and a map | `consumeSeparators`, `parsePropertyList` and `parseListOrMap` in `ParserImpl.kt`; `README.md`, "Separators And Newlines" |
| What may stand between a property's name and its value, with its open question | `parsePropertyAssignment` in `ParserImpl.kt`; `README.md`, "Separators And Newlines" |
| How a list is told from a map, and the empty map `[:]` | `Candidate` and `parseListOrMap` in `ParserImpl.kt`; `README.md`, "Map Types" |
| A map key, an identifier or any value at every entry, and the key a message shows | `IdentifierValue`; `parseMapKey` and `keyDisplay` in `ParserImpl.kt`; `README.md`, "Map Types" |
| A `///` run: the item it documents, a run with no item after it, a run at a value position and two runs before one item | `collectDocComment` and `rejectStrayDocComment` in `ParserImpl.kt`; `xdl-doc-comments.md` §3, with its deviations and its open question |
| A name at a name position, and the message for a reserved keyword | `expectIdentifier` in `ParserImpl.kt` |
| The token kinds, the newline token and the two reserved keywords | `TokenKind` in `Token.kt`; `README.md`, "Names And Keywords" |
| The mapping of a `TokenList` ordinal to a `TokenKind`, and why it is in this module | `KINDS` in `Token.kt`; `TokenList` in `:xdl-text` |
| Where an error at the end of input is reported, which the invalid scenarios assert | `failExpectedAfter` and `failExpectingClose` in `ParserImpl.kt` |
| The nesting limit of lists, maps and blocks, and why there is one | `nested` and `MAX_NESTING_DEPTH` in `ParserImpl.kt` |
| The lexer, its newline runs, its first token-list size, and why it scans a `CharArray` | `Lexer`, `readNewlineRun`, `ESTIMATED_CHARS_PER_TOKEN` and the comments in `tokenize` |
| The identifier class, which is changed together with the `identifier` rule of `tree-sitter/tree-sitter-xdl/grammar.js`, and the symbol and raw-string literals | `README.md`, "Names And Keywords", "Symbol" and "Raw Strings"; `isIdentCont` in `Lexer.kt` |
| Why the surface tokenization reclassifies no token | `lexTokens` |

## Build and test

`./gradlew :xdl-data:test` runs the tests; `test` is the alias the multiplatform convention registers
for `jvmTest`, and a `--tests` filter goes to `:xdl-data:jvmTest`. The tests are JVM-only, as in every
multiplatform module of the build. The test classes in `src/jvmTest/kotlin/xdl/data/` are
`GoldenSpec`, `RangeInvariantSpec`, `LexerSpec`, `LexTokensSpec` and `ParserLimitsSpec`; what each
checks is in its doc comment. `ErrorFormatter` writes the error text an invalid scenario holds, and
`Dumper`, in `:data-fixtures`, the AST text a valid one holds.

The golden scenarios, their loader and `Dumper` are in the module `:data-fixtures`, the scenarios in
`libs/data-fixtures/src/main/resources/data-scenarios/`. Why they are a module and not test
fixtures is stated in `libs/data-fixtures/build.gradle.kts`. The scenarios are edited by hand; no
flag writes them again.

The tests of other modules read the valid scenarios too. Each valid one is also a corpus test of
the tree-sitter grammar `tree-sitter/tree-sitter-xdl` once `./gradlew :tree-sitter:run` has
written the corpus again, and CI fails on a committed corpus file that is out of date. The grammar mirrors this
parser, so a change of the syntax here needs the same change in its `grammar.js`, and through it
in `XdlTranslator` of `:tree-sitter` (`docs/specs/tree-sitter-grammars.md` §1.2 and §2).
