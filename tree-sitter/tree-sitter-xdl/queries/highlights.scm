; The highlight captures of the configuration language, with the capture names of nvim-treesitter, as in
; `tree-sitter/tree-sitter-xdls/queries/highlights.scm`. The language has no keyword but `true` and `false`, and no
; namespace but the package segments of a qualified head.

; region Keywords
[
  "true"
  "false"
] @boolean
; endregion

; region Names
; The head of a top-level body, the block name of a root. The last pattern of the file captures the package segments
; of a qualified component as `@namespace`.
(source_file (named_block name: (scope_expr [(identifier) @variable (qualified_name (identifier) @variable)])))

; The head of a typed record, which names a type.
(property_assignment value: (named_block name: (scope_expr [(identifier) @type (qualified_name (identifier) @type)])))
(map_entry (named_block name: (scope_expr [(identifier) @type (qualified_name (identifier) @type)])))
(list_value (named_block name: (scope_expr [(identifier) @type (qualified_name (identifier) @type)])))

(property_assignment name: (identifier) @property)

; A bare identifier as a map key.
(identifier_value (identifier) @property)
; endregion

; region Literals
; TODO: Capture `raw_string_literal` as `@string` too (root `README.md`, "Raw Strings"). Today no pattern captures a
; raw string.
(string_literal)   @string
(escape_sequence)  @string.escape
(int_literal)      @number
(float_literal)    @number
(symbol_literal)   @string.special.symbol
; endregion

; region Comments
(doc_comment)  @comment.documentation
(line_comment) @comment
; endregion

; region Punctuation
[
  "{" "}" "[" "]"
] @punctuation.bracket

[
  ":" "," "."
] @punctuation.delimiter
; endregion

; region Package segments
; Deliberate: this pattern is the last of the file, and not beside the patterns of the heads above. It overrides their
; captures on the package segments, since in nvim-treesitter the last pattern that captures a node sets its highlight.
(qualified_name (identifier) @namespace . ".")
; endregion
