; The injection of markdown into the `///` doc comments, whose text is markdown (`docs/specs/xdl-doc-comments.md` §2),
; as in `tree-sitter/tree-sitter-xdls/queries/injections.scm`, which states how the injection works.

((doc_comment) @injection.content
  (#offset! @injection.content 0 3 0 0)
  (#set! injection.language "markdown")
  (#set! injection.combined))
