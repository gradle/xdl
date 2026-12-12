# text

The lexical and positional substrate the two parsers are built on, `:xdl-schema` and `:xdl-data`, and the
only module below them: the source offset and its translation to a line and column, the packed
token storage and the parser base, the literal scanners both lexers share, the surface
tokenization, the float-literal spelling, and the three readers of a `///` doc comment's text.

Production dependencies: none but the compile-only `:xdl-annotations` of the `xdl.published-library`
convention. The module is an `api` dependency of `:xdl-schema` and `:xdl-data`, so its types are part of
their public surface, and a change here reaches every module that depends on either parser. The
module is published as `org.gradle.xdl:xdl-text`, by the `xdl.published-library` convention. The
gradle/gradle build takes it from a Maven repository, like every `org.gradle.xdl`
module.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment, in
`src/commonMain/kotlin/xdl/text/`.

| Fact | Home |
|---|---|
| The offset a node or a token carries, and why it is one `Int` | `Loc` in `SourceMap.kt` |
| The translation of an offset to a line and column, and when the line table is built | `SourceMap` |
| The `documentName:line:column` prefix of a diagnostic, and how a diagnostic uses it | `locationPrefix` in `SourceMap.kt` |
| The span of an AST node | `Located` |
| The parse error both parsers report | `ParseError` |
| The packed token layout, the ordinal kinds and the length field | `TokenList` |
| The parser base that reads token indices, and the exception that ends a parse | `TokenCursor` and `ParseException` in `TokenCursor.kt` |
| The surface tokenization and its readers | `TextToken` and `TextTokenKind` in `Token.kt` |
| The scanners of string, raw-string, number and `///` literals, and why they are `inline` | `LiteralScanners` |
| The `//` comment sweep and its merge with a lexer's tokens | `scanLineComments`, `mergeLineComments` and `buildTextTokens` in `LineComments.kt` |
| The string skipping of a character-level scan, and how it tells a raw string from a regular one | `skipString` and `skipStringLiteral` in `LineComments.kt` |
| The float-literal spelling, and why `Double.toString` is not used | `renderDouble` in `NumberRendering.kt` |
| The CommonMark span rules of a `///` text, and why the doc escaper and the reference scanner both read under them | `DocMarkdownSpans`; `docs/specs/xdls-doc-references.md` §4 for the sharing, §9 for the link destination |
| The doc-reference grammar, with the shape of a nameless union branch | `DocReferenceScanner`; `xdls-doc-references.md` §2 and §7.11 |
| The map from an offset in a doc text to its source offset | `DocTextMap` |

The packed token layout and the one-`Int` location are performance invariants of the build
(`TokenList`, and `Loc` in `SourceMap.kt`). The spelling of `renderDouble` must be the same on
the JVM and on Kotlin/JS; a difference fails the playground's comparison of its golden cases
(`js/playground/golden/diff-all.sh`).

## Build and test

`./gradlew :xdl-text:test` runs the tests; `test` is the alias the multiplatform convention registers
for `jvmTest`. The module has a `jvm` and a `js` target compiled from the same `commonMain`
sources, and its tests are JVM-only, as in every multiplatform module of the build. The six test
classes in `src/jvmTest/kotlin/xdl/text/` are `SourceMapSpec`, `LineCommentsSpec`,
`NumberRenderingSpec`, `DocMarkdownSpansSpec`, `DocReferenceScannerSpec` and `DocTextMapSpec`;
what each checks is in its doc comment. `LiteralScanners`, `TokenList` and `TokenCursor` have no
test of their own here beyond `DocTextMapSpec`'s agreement run over `scanDocComment`; the lexer and
parser tests of `:xdl-schema` and `:xdl-data` run them.
