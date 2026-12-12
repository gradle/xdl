; The indentation of the configuration language, for the indent module of nvim-treesitter, with the captures of
; `tree-sitter/tree-sitter-xdls/queries/indents.scm`, which gives the reason for each. Each node in braces or brackets
; is an `@indent.begin`.

[
  (named_block)
  (anonymous_block)
  (list_value)
  (map_value)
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
