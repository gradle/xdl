# format

The canonical formatter of the schema language and the configuration language: `Formatter.format`
gives the canonical form of a `.xdls` or `.xdl` source. This README is for a maintainer of the
module. The canonical format, its rules with the reasons recorded for them, and each place where the
code does not meet a rule today, are specified in
[`docs/specs/canonical-format.md`](../../docs/specs/canonical-format.md).

Production dependencies: `:xdl-schema` and `:xdl-data`, for the parser and the surface tokenization of each
language, and `:xdl-text`, for the types the two share, such as `Located`, `SourceMap` and `TextToken`.
All three are `implementation` dependencies, since the public surface of the module, `Formatter`,
takes text and returns text or values of its own, and no type of theirs appears in it. The module has a `jvm` and a `js`
target compiled from the same `commonMain` sources. The module is published as
`org.gradle.xdl:xdl-format`, by the `xdl.published-library` convention; the modules of this build
consume it through the build.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment, in
`src/commonMain/kotlin/xdl/format/`.

| Fact | Home |
|---|---|
| The canonical format: the contract, the comments, the layouts of blocks and lists, the empty lines and the literals, with their recorded reasons | `docs/specs/canonical-format.md` |
| The entry point, the width, and a source that does not parse | `Formatter`, `Formatter.format` and `Formatter.formatOrFailure` |
| The intermediate representation and its forms | `Doc` in `Doc.kt` |
| The layout of a `Doc` for a width, and the bound on its work | `Renderer` |
| The comments of a document, the `///` runs it leaves out, and the order in which a printer drains them | `CommentTracker` |
| What a missing drain before a `}` or a `]` does | `closingComments` in `Blocks.kt` |
| The inline and the multi-line form of a block in braces | `chooseBracedBlock`, `blockFitsInline`, `inlineBracedBlock`, `bracedBlock` and `propertyGroup` in `Blocks.kt` |
| The layout of a list, a map or a set | `bracketGroup` in `Brackets.kt` |
| The literals copied from the source | `Lexemes.kt` |
| The scans of the source between two nodes: empty lines, newlines and a trailing marker | `SourceScan.kt` |
| The printer of each language | `XdlPrinter` and `XdlsPrinter` |
| The format of a scenario file | `loadCases` and `loadLanguageCases` in `src/jvmTest/kotlin/xdl/format/FormatCases.kt` |

## Build and test

`./gradlew :xdl-format:test` runs the tests; `test` is the alias the multiplatform convention registers
for `jvmTest`, and a `--tests` filter goes to `:xdl-format:jvmTest`. The tests are JVM-only, as in every
multiplatform module of the build. What each test class checks is in its doc comment, in
`src/jvmTest/kotlin/xdl/format/`, and §7 of the spec names the tests that check its rules.

The golden scenarios of the format, each a source with its canonical form, are the YAML files of
`src/jvmTest/resources/format-scenarios/`. They are edited by hand; no flag writes them again.
`IdempotenceSpec` also reads the valid scenarios of `:schema-fixtures` and `:data-fixtures`, and
`FidelitySpec` those of `:data-fixtures`, so a scenario added there is formatted by them too.

The formatter also runs on Kotlin/JS, in the playground, where no test of this module runs. A
change of `commonMain` here is checked on both platforms by the playground's comparison of its
golden cases, `js/playground/golden/diff-all.sh`, which holds format cases. How to run it is in
[`js/playground/README.md`](../../js/playground/README.md), and CI runs it in the `js-parity` job of
`.github/workflows/test.yml`.
