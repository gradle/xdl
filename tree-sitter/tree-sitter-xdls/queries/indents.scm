; The indentation of the schema language, for the indent module of nvim-treesitter. Each node in braces or brackets but
; the set of a predicate is an `@indent.begin`. A `}` or a `]` is an `@indent.branch`, the capture of a closing bracket
; in the queries of nvim-treesitter, such as those of JSON.
;
; `(ERROR)` is an `@indent.begin` too, for a document in the middle of an edit, such as `record {` with no name yet.
; Without it, the `}` of such a document is an `@indent.branch` with no `@indent.begin` around it, and the module
; indents it to a negative column.
;
; A `}` or a `]` is also an `@indent.end`. Without it, the module indents an empty line after the line of the bracket
; as the body of the closed node. Between two top-level declarations, that line is then two spaces deep.

[
  (root_decl)
  (record_decl)
  (trait_decl)
  (extension_decl)
  (body_block)
  (list_type)
  (map_type)
  (ERROR)
] @indent.begin

[
  "}"
  "]"
] @indent.branch

[
  "}"
  "]"
] @indent.end
