; The fold ranges of the schema language, one for each node in braces or brackets but the set of a predicate. This
; query lists a node that may stand on one line too, such as a `list_type` or a `map_type`. A folding engine, such as
; the `foldexpr()` of nvim-treesitter, folds no node that spans one line.

[
  (root_decl)
  (record_decl)
  (trait_decl)
  (extension_decl)
  (body_block)
  (list_type)
  (map_type)
] @fold
