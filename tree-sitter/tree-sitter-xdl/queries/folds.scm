; The fold ranges of the configuration language, one for each node in braces or brackets. This query lists a node that
; may stand on one line too, such as a `list_value` or a `map_value`. `tree-sitter/tree-sitter-xdls/queries/folds.scm`
; does the same, and gives the reason.

[
  (named_block)
  (anonymous_block)
  (list_value)
  (map_value)
] @fold
