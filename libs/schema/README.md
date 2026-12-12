# schema

The model and parser of the schema language, the `.xdls` sources that declare roots, records,
traits, extensions and type aliases. The module holds the AST of a source, the parser that builds
it, and the surface tokenization, for the tools that read a schema without parsing it. This README
is for a maintainer of the module. The language is specified in the root
[`README.md`](../../README.md), which the comments cite by heading.

The public surface is `Parser`, `ParseResult`, `lexTokens` and the AST package `xdl.schema.ast`;
the lexer, the token kinds and the parser implementation are internal.

Production dependencies: `:xdl-text`, and nothing else but the compile-only `:xdl-annotations` of the
`xdl.published-library` convention; why `:xdl-text` is an `api` dependency is the `Deliberate:` in
`build.gradle.kts`. A change of the `xdl.text` types this module exposes reaches every consumer of
this module. The module has a `jvm` and a `js` target compiled from the same `commonMain` sources.
The module is published as `org.gradle.xdl:xdl-schema`, by the `xdl.published-library` convention.
The gradle/gradle build takes it from a Maven repository, like every `org.gradle.xdl`
module.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment, in
`src/commonMain/kotlin/xdl/schema/`. The language rules are in the root `README.md`, cited here by
heading.

| Fact | Home |
|---|---|
| The two entry points, and what each is for | `Parser` in `Parser.kt`, `lexTokens` in `PublicLexer.kt` |
| The result of a parse, and why an invalid one holds one error | `ParseResult` |
| The parser, one instance per parse, which stops at the first error | `ParserImpl` |
| The AST and the span of a node | `SchemaNode` in `ast/Nodes.kt`; `Located` in `:xdl-text` |
| Where the range of a declaration, a property and a union branch starts | `TopLevelDecl`, `PropertyDecl` and `UnionBranch` |
| The declared name of a root, and its block name | `TopLevelDecl.name` and `BodyBlock` |
| Where a union and a refinement may stand, and when a single branch is a union | `TypeExpr`, `UnionType` and `RefinedType`; `parseAliasRhs` and `parseTypeExpr` in `ParserImpl.kt` |
| The type with no `\|`, of a property, a container and each union branch | `parseAtomType` in `ParserImpl.kt` |
| The refinement predicates, and what the parser checks of them | `RefinedType`, `Predicate` and its four forms; `README.md`, "Refinement Types" |
| The refinement keywords `where`, `it`, `length`, `matches` and `in`, lexed as identifiers | `RefinementKeyword` in `ParserImpl.kt` |
| Why the AST carries the offset of a refinement keyword | `RefinedType.whereLoc` |
| The token kinds, and the ten structural and seven reserved keywords | `TokenKind` and the region "Facts about a kind" in `Token.kt`; `README.md`, "Names And Keywords" |
| A structural keyword read as a name: in a body, after a `\|`, and in `lexTokens` | `canStartProperty` and `canStartBranchAfterDocs` in `ParserImpl.kt`, `namesSomething` in `PublicLexer.kt`; `README.md`, "Names And Keywords", with its open question on a structural keyword after a `\|` |
| The `closed` modifier, and the declarations that take it | `parseTopLevelDecl` and `takesClosed` in `ParserImpl.kt`; `README.md`, "Nested Extensibility" |
| The optional commas of a property list | `parsePropertyList` in `ParserImpl.kt`; `README.md`, "Properties" |
| A `///` run: one token, its text, and what it documents | `DocComment`, and `LiteralScanners.scanDocComment` in `:xdl-text`; `README.md`, "Documentation" |
| A name at a name position, and the message for a reserved keyword | `expectIdentifier` in `ParserImpl.kt` |
| Where an error at the end of input is reported, which the invalid scenarios assert | `failExpectedAfter` and `failExpectingClose` in `ParserImpl.kt` |
| The nesting limit of list and map types, and why there is one | `nested` and `MAX_NESTING_DEPTH` in `ParserImpl.kt` |
| The lexer, its keyword test, its first token-list size, and why it scans a `CharArray` | `Lexer`, `couldBeKeyword`, `ESTIMATED_CHARS_PER_TOKEN` and the comments in `tokenize` |
| The identifier class, which is changed together with the `identifier` rule of `tree-sitter/tree-sitter-xdls/grammar.js`, and the symbol and raw-string literals | `README.md`, "Names And Keywords", "Symbol" and "Raw Strings"; `isIdentStart`, `isIdentCont` and `isSymbolCont` in `Lexer.kt` |
| A string literal, one node for a regular and a raw one | `StringLiteral` |
| The names of `PrimitiveKind`, which `:xdl-eval` repeats | `PrimitiveKind` |
| The package and imports of a file, as segments or as a dotted name | `ast/Accessors.kt` |
| The spelling in which other modules show a type | `surfaceString` in `ast/Surface.kt` |

## Build and test

`./gradlew :xdl-schema:test` runs the tests; `test` is the alias the multiplatform convention registers
for `jvmTest`, and a `--tests` filter goes to `:xdl-schema:jvmTest`. The tests are JVM-only, as in
every multiplatform module of the build. The test classes in `src/jvmTest/kotlin/xdl/schema/` are
`GoldenSpec`, `RangeInvariantSpec`, `LexerSpec`, `LexTokensSpec` and `ParserLimitsSpec`, with
`SnapshotRefinements` below; what each checks is in its doc comment. `Dumper` and `ErrorFormatter`
write the two text forms the golden scenarios hold, an AST and an error list, each described in its
doc comment.

The golden scenarios and their loader are in the module `:schema-fixtures`, the scenarios in
`libs/schema-fixtures/src/main/resources/schema-scenarios/`. Why they are a module and not test
fixtures is stated in `libs/schema-fixtures/build.gradle.kts`. The scenarios are edited by hand;
no flag writes them again. For a new scenario of `refinements.yaml`, `SnapshotRefinements` prints
the AST text of the sources it lists, when run with
`./gradlew :xdl-schema:jvmTest -Dxdl.snapshot=true --tests '*SnapshotRefinements*'`.

The tests of other modules read the valid scenarios too. Each valid one is also a corpus test of the
tree-sitter grammar `tree-sitter/tree-sitter-xdls` once `./gradlew :tree-sitter:run` has written
the corpus again, and CI fails on a committed corpus file that is out of date. The grammar mirrors this
parser, so a change of the syntax here needs the same change in its `grammar.js`, and through it
in `XdlsTranslator` of `:tree-sitter` (`docs/specs/tree-sitter-grammars.md` §1.2 and §2).
