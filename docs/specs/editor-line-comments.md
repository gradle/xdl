# Line comments in the text editors

This spec gives how a client comments lines out, and how it continues a comment on Enter. The
clients are those that edit `.xdl` and `.xdls` text: the IntelliJ plugin (`editors/intellij/plugin`),
the VS Code extension (`editors/code`), the web playground (`js/playground-app`), Neovim and Emacs.
LSP has no request for the toggle, so each client toggles on its own side. For Enter, the
language server continues the comment in its answer to `textDocument/onTypeFormatting`, and
IntelliJ takes it from there. The other clients continue the comment on their own side.

Neither language has a block comment. `//` opens a line comment, and `///` opens a doc comment. A
doc comment is content attached to the next item, not a commented-out line. A block comment syntax
would be a language change, in both lexers, both tree-sitter grammars and the formatter's comment
tracker. It is not planned.

## 1. Toggling (Cmd+/ or Ctrl+/)

- The lines toggled are those the selection touches, or the caret's line. A selection that ends at
  the start of a line leaves that line out.
- When every non-blank line is commented, each loses its `//` and one space after it. Otherwise
  each non-blank line gains `// `, at the smallest indent among them, so a block keeps its shape.
  Blank lines are left alone unless every line is blank. Then each gains `// ` after its indent.
- A line is commented when it starts, after its indent, with two slashes or more than three. A
  `///` doc comment is content. A toggle comments it out as `// /// …` and back, and does not
  strip it to `/ …`.
- The selection stays on the toggled lines. In IntelliJ a toggle with no selection moves the caret
  down a line, as the platform's does for other languages; the playground keeps it in place.

## 2. Continuing a comment on Enter

- Enter with the caret past the slashes of a comment continues the comment on the new line. The
  new line gets the same run of slashes (`//`, `///`, or longer), and the run of blanks right after
  the slashes, up to the caret. So `//  note  |` gives `//  `, without the blanks after `note`.
- The comment may follow code on the line (`name "x" // note`). The new line takes the indent of
  the line, not the column of the comment.
- Slashes inside a string literal open no comment (`"http://…"`). A string is read as the lexers
  read it. A regular string ends at an unescaped quote, and a raw string (`r"…"`) at the next
  quote. The code does not meet this today for an `r"` right after a number literal. The lexers
  read a raw string there, and the continuation a regular one, so `a 5r"x\" // c` continues no
  comment. The `TODO` of `LineComments.commentStart` marks the work.
- Enter before the comment, or between its slashes, adds nothing.
- The text the Enter moves down loses its leading blanks, so `// a| b` gives `// a` and `// b`.

The VS Code, Neovim and Emacs packages do not meet this section today, each in its own cases:

- VS Code appends one space after the slashes, and not the run of blanks. It continues no `////`.
  It reads a raw string as a regular string, in which `\"` is an escape, so `a r"x\" // c`
  continues no comment. The `TODO` is in the file comment of `editors/code/extension.js`.
- Neovim continues `////` as `///` in a `.xdls` file, and no comment that follows code. In a
  `.xdl` file it continues no comment. The `TODO`s are above `vim.bo.comments` in
  `editors/nvim/ftplugin/xdls.lua` and above `vim.bo.commentstring` in
  `editors/nvim/ftplugin/xdl.lua`.
- Emacs continues no comment that follows code in `xdls-ts-mode`, and no comment at all in
  `xdl-ts-mode`. The `TODO`s are in the section "Comment continuation" of `xdls-ts-mode.el` and
  above `xdl-ts-mode-newline` in `xdl-ts-mode.el`, both under
  `editors/emacs/spacemacs-layer/xdl/local/`.

## 3. Per client

| Client | Toggle | Enter |
|---|---|---|
| IntelliJ | `XdlCommentByLineAction`, on the platform action's shortcut and in its Code menu group, enabled and shown in these files only (the platform's declines plain text) | the server, through LSP4IJ's on-type formatting (`OnTypeIndent` in `:xdl-lsp`, `docs/specs/intellij-lsp4ij-plugin.md` §4.5) |
| Playground | `LineComments` of `:xdl-lsp-core`, bound in the editor's key handler | the same, in the Enter handler that carries the indent |
| VS Code | `language-configuration.json` `comments.lineComment` | its `onEnterRules`, one per marker |
| Neovim | `commentstring` of both ftplugins, which `gc` reads | in `.xdls`, the leaders of `comments` with the `formatoptions` flags `r` and `o` (`ftplugin/xdls.lua`); in `.xdl`, none today (§2) |
| Emacs | `comment-start` and `comment-start-skip`, which `M-;` and `comment-line` read | in `xdls-ts-mode`, `xdls-ts-mode-newline` on RET and the mode's `o` and `O` under evil; in `xdl-ts-mode`, none today (§2) |

The rule is written once per Gradle build. It is `LineComments` in the commonMain of
`:xdl-lsp-core`, which the server and the playground both use. The plugin has a copy of its toggle
(`org.xdl.ide.LineComments`). `LineCommentsSpec` tests the shared rule, and `LineCommentsTest` runs
its toggle cases against the copy. The server applies the continuation to the line as it was before
Enter, which is the previous line followed by the text after the caret. One edit replaces the
blanks around the caret with the indent and the marker, so LSP4IJ puts the caret after the marker.
The built-in toggle of VS Code reads `///` as commented, so there an uncomment strips a doc comment.
Its continuation rules apply wherever the comment is before the caret. The built-in toggles of
Neovim and Emacs do not meet §1 either. Neovim's `gc` uncomments `/// doc` as `/ doc`. Emacs reads
every run of slashes as a comment start, so its uncomment turns `/// doc` into `doc` and `//// x`
into `x`. The `TODO`s are above `vim.bo.commentstring` in both ftplugins and above `comment-start`
in both Emacs modes.

## 4. Known gaps

- A line inside a string that spans lines, a raw string or a regular string with an escaped line
  break, is toggled like any other line, and Enter there may continue a `//` that is string
  content. The toggle reads only the selected lines, and the continuation only the caret's line.
  Only a scan from the start of the document, as a lexer makes, finds a string that spans lines.
  The `TODO`s of `LineComments.toggle` and `LineComments.continuation` mark the work.
