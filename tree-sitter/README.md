# tree-sitter

The bridge between the Kotlin parsers of the XDL languages and their two tree-sitter grammars, and
the grammars themselves. The module writes a corpus for each grammar from the golden scenarios of
the Kotlin parser, and runs `tree-sitter test` against it. This README is for a maintainer of the
module and of the grammars. How a grammar relates to its parser, and why its corpus is written from
the golden scenarios, are specified in
[`docs/specs/tree-sitter-grammars.md`](../docs/specs/tree-sitter-grammars.md).

```
tree-sitter/
  build.gradle.kts, src/   the Gradle module :tree-sitter
  tree-sitter-xdls/        the grammar of the schema language
  tree-sitter-xdl/         the grammar of the configuration language
```

Each grammar directory has a README for an editor integrator who uses the grammar.

Production dependencies: `:xdl-schema` and `:xdl-data`, whose parsers build the AST each translator reads,
and `:schema-fixtures` and `:data-fixtures`, which hold the golden scenarios. All four are
`implementation` dependencies. The module is a plain-JVM Kotlin module (`xdl.kotlin-module`), with
the `application` plugin for its `run` task. Nothing is published.

The grammar directories are not Gradle projects. A grammar is written in the grammar DSL of
tree-sitter, and the tree-sitter CLI generates its parser in C. The rebuild tasks of `:tree-sitter`
run the CLI. A grammar directory holds no Gradle file, and can be lifted into a repository of its
own with `git subtree split`.

## Where the facts are

| Fact | Home |
|---|---|
| How a grammar relates to its parser, what a tree holds, and why the corpus is written from the golden scenarios | `docs/specs/tree-sitter-grammars.md` |
| The reasons for the rules of a grammar, and each place where the grammar and its parser read a document differently | the comments of each `grammar.js` |
| What each query captures, and why | the comments of the `.scm` files under each grammar's `queries/` |
| The writing of the corpora, and what the output depends on | `main` in `src/main/kotlin/xdl/treesitter/Main.kt` |
| The format of a corpus block, and the files that a run replaces | `CorpusWriter` |
| Which golden scenarios are read, and in which order | `XdlsScenarioReader` and `XdlScenarioReader` |
| The S-expression of a parse, and what a change to a grammar requires of its translator | `XdlsTranslator` and `Sexp` |
| What the translator of the configuration language reads from the source besides the AST | `XdlTranslator` |
| The rebuild tasks, the ABI of a generated parser, the `.so` name and the pinned version of the CLI | `registerRebuildGrammarTask` and `ciPinnedTreeSitterCli` in `build.gradle.kts` |
| What the integration test runs, and when it is skipped | `TreeSitterIntegrationSpec`, and `tasks.test` in `build.gradle.kts` |
| What CI checks | the `tree-sitter` job of `.github/workflows/test.yml` |

The Kotlin sources are in `src/main/kotlin/xdl/treesitter/`, and the tests in
`src/test/kotlin/xdl/treesitter/`.

## Toolchain

The Kotlin code of the module needs only Gradle. The work on the grammars needs three tools:

- the tree-sitter CLI. Regenerating a parser requires the version that CI pins,
  `ciPinnedTreeSitterCli` in `build.gradle.kts`, which `npm install -g tree-sitter-cli@<version>`
  installs. A package manager may install another version.
- Node.js, with which `tree-sitter generate` evaluates `grammar.js`.
- a C compiler, with which `tree-sitter test` and `tree-sitter build` compile `src/parser.c`.

| Platform | Install of the CLI |
|---|---|
| macOS | `brew install tree-sitter-cli` |
| Debian/Ubuntu | `apt install tree-sitter-cli` |
| Arch | `pacman -S tree-sitter-cli` |
| Fedora | `dnf install tree-sitter-cli` |
| any, with npm | `npm install -g tree-sitter-cli@<version>` |
| any, with cargo | `cargo install tree-sitter-cli` |

## Writing the corpora again

```sh
./gradlew :tree-sitter:run
```

`run` writes `tree-sitter-xdls/test/corpus/from-schema-goldens/` and
`tree-sitter-xdl/test/corpus/from-data-goldens/` again, from the valid golden scenarios of
`:schema-fixtures` and `:data-fixtures`. Run it after a golden scenario is added, changed or
removed, or a translator is changed, and commit the corpus with the change. The `run` task works
from the repository root, whatever directory Gradle is started from. The files of those two
directories are written by `run` only, and an edit by hand is lost at the next run. The blocks
written by hand are in each grammar's `test/corpus/handwritten.txt`.

## Rebuilding the grammars

```sh
./gradlew :tree-sitter:rebuildGrammars     # both grammars
./gradlew :tree-sitter:rebuildXdlsGrammar  # the grammar of the schema language
./gradlew :tree-sitter:rebuildXdlGrammar   # the grammar of the configuration language
```

A rebuild task runs `tree-sitter generate --abi 14` in the grammar directory, which writes its
`src/` again from its `grammar.js`. It then compiles the parser to `xdls.so` or `xdl.so` in the
grammar directory, the library that the Neovim and Emacs packages under `editors/` load. The
reasons for the ABI, the `.so` name and the pinned version of the CLI are in `build.gradle.kts`.

After a change to a `grammar.js`, run its rebuild task with the pinned version of the CLI, and
commit `src/` with the change. A rebuild task warns when the CLI on `PATH` is another version. A
change to the named nodes or the fields of a parse requires more changes, which
`docs/specs/tree-sitter-grammars.md` §2 names.

The `examples/` of each grammar hold sample documents. Each is a copy of the skill example of the
same name, under `agents/skills/xdl-lang/skills/xdl-authoring/reference/examples/`, and is changed
with it. `GalleryValiditySpec` in `:agent-skills-tests` asserts that each copy equals its skill
example.

## Testing

`./gradlew :tree-sitter:test` runs three test classes. `XdlsTranslatorSpec` and
`XdlTranslatorSpec` compare the output of each translator with expected S-expressions, and need no
CLI. `TreeSitterIntegrationSpec` runs `tree-sitter test` in each grammar directory, which parses
the corpus and compiles the queries. Without the CLI on `PATH`, the build reports its two tests as
skipped, not as passed. `./gradlew :tree-sitter:check` runs the same tests.

In a grammar directory, `tree-sitter test` runs the same check with only the CLI and a C compiler.

The `tree-sitter` job of `.github/workflows/test.yml` installs the pinned CLI, writes the corpora
again and runs the tests. It fails when a committed corpus file differs from what `run` writes, and
when a committed parser differs from what its `grammar.js` generates. Each check is described at
its step of the workflow.
