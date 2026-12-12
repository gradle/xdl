# tree-sitter-xdl

The tree-sitter grammar of the XDL configuration language, the language of `.xdl` files. It gives
an editor the syntax tree of a configuration, for highlighting, folding, indentation and incremental
reparsing. This README is for an editor integrator who uses the grammar, from the XDL repository or
from a copy of this directory.

The language is specified in the root `README.md` of the XDL repository
([`../../README.md`](../../README.md)). The grammar follows the structure of the language's Kotlin
parser, and does not validate a document. It gives no message of the language. An editor takes the
diagnostics of a document from the XDL language server. In the XDL repository, the relation of the
grammar to the parser is specified in `docs/specs/tree-sitter-grammars.md`.

## Contents

- `grammar.js`: the grammar. Its comments give the reasons for its rules, and state each place
  where the grammar reads a document differently from the Kotlin parser.
- `src/`: the parser that `tree-sitter generate` writes from `grammar.js`, committed. `parser.c` is
  the only C source, with no external scanner. `node-types.json` lists the node types of a tree and
  their fields.
- `queries/`: the highlight, fold, indent and injection queries (see "Queries").
- `test/corpus/`: the corpus tests. Those of `from-data-goldens/` are written from the golden
  scenarios of the Kotlin parser, and those of `handwritten.txt` by hand.
- `examples/`: sample configurations.

## Building

The language is named `xdl`, and its parser exports the function `tree_sitter_xdl`. Build the shared
library with the tree-sitter CLI, or with only a C compiler:

```sh
tree-sitter build --output xdl.so
cc -shared -fPIC -O2 -I src src/parser.c -o xdl.so
```

Without `--output`, `tree-sitter build` gives the library the suffix of the platform, such as
`.dylib` on macOS. Name the file as your editor expects. The Neovim and Emacs packages of the XDL
repository load `xdl.so` on every platform.

The committed parser declares ABI 14 (`LANGUAGE_VERSION` in `src/parser.c`). ABI 15, which newer
versions of the CLI write by default, requires a tree-sitter runtime of 0.25 or later, while ABI 14
also loads in some older runtimes, such as that of Neovim 0.10. To keep ABI 14, regenerate the
parser with `tree-sitter generate --abi 14`.
`tree-sitter generate` evaluates `grammar.js` with Node.js. Building from `src/` does not need
Node.js.

## Queries

The queries use the capture names of nvim-treesitter. An editor with fewer names falls back to a
shorter prefix of a name, such as `@string` for `@string.escape`.

`queries/highlights.scm` captures:

| Capture | What it captures |
|---|---|
| `@boolean` | `true`, `false`, the only keywords of the language |
| `@variable` | each segment of the head of a top-level body, the block name of a root |
| `@type` | each segment of the head of a typed record, at a value position |
| `@property` | the name of a property, and a map key written as a bare identifier |
| `@namespace` | each package segment of a qualified head, such as `a` in `a.Dep` |
| `@string`, `@string.escape` | a quoted string, and each escape in it |
| `@number` | an integer or a float |
| `@string.special.symbol` | a symbol, such as `:info` |
| `@comment.documentation`, `@comment` | a `///` doc comment line, and a `//` comment |
| `@punctuation.bracket` | `{`, `}`, `[`, `]` |
| `@punctuation.delimiter` | `:`, `,`, `.` |

The last segment of a qualified head, which names the declaration, keeps the capture of its
position. The `@namespace` pattern is the last of the file, since in nvim-treesitter the last
pattern that captures a node sets its highlight. A raw string, `r"…"`, has no capture today (the
`TODO` in `queries/highlights.scm`).

`queries/folds.scm` captures as `@fold` each block, with or without a head, each list and each map.
`queries/indents.scm` gives the captures of the indent module of nvim-treesitter: `@indent.begin`
for the same nodes and for an `ERROR` node, and `@indent.branch` and `@indent.end` for each `}` and
`]`. `queries/injections.scm` injects markdown into the `///` doc comments, joining the `///` lines
of a document into one markdown document.

## Testing

```sh
tree-sitter test                                              # the corpus tests, and a compile of the queries
tree-sitter parse examples/web-app.xdl                        # the tree of a document
tree-sitter query queries/highlights.scm examples/web-app.xdl # the captures of a query
```

The directory has no `tree-sitter.json`, so `tree-sitter highlight` finds no language for a `.xdl`
file. `tree-sitter query` shows the captures instead.

## Maintenance

The grammar is maintained in the XDL repository, with the Gradle module `:tree-sitter`, which writes
the corpus of `from-data-goldens/`. How to write the corpus again, how to regenerate `src/` with the
version of the CLI that the repository pins, and how the tests run in CI, are in
[`../README.md`](../README.md), `tree-sitter/README.md` in the repository.
