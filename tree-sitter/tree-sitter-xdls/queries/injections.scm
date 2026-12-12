; The injection of markdown into the `///` doc comments, whose text is markdown (root `README.md`, "Documentation").
;
; The grammar has a `doc_comment` for each `///` line (see `doc_comment` in `tree-sitter/tree-sitter-xdls/grammar.js`).
; `#offset! 0 3 0 0` moves the start of each line past its `///`, and `injection.combined` joins the lines into one
; markdown document. The markdown parser reads a fenced code block, a heading and a list as markdown blocks there, since
; each line starts at column 0.
;
; The F# grammar of tree-sitter injects XML into its `///` comments the same way.

((doc_comment) @injection.content
  (#offset! @injection.content 0 3 0 0)
  (#set! injection.language "markdown")
  (#set! injection.combined))
