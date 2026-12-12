; The highlight captures of the schema language. They are the dotted capture names of nvim-treesitter, which its
; `CONTRIBUTING.md` lists. An editor with fewer names falls back to a shorter prefix of a name, such as `@keyword` for
; `@keyword.type`.

; region Keywords
; The patterns of the structural keywords also capture a name whose text is one of them, beside the capture of its
; position (see `_name` in `tree-sitter/tree-sitter-xdls/grammar.js`).

; The keywords that declare a type, as `class` does in other languages.
[
  "root"
  "record"
  "trait"
  "extension"
  "type"
] @keyword.type

[
  "package"
  "import"
] @keyword.import

[
  "with"
  "for"
  "closed"
  "where"
] @keyword

; The operators of a refinement predicate. This pattern captures no name `matches` or `in` outside a refinement (see
; `refined_type` in `tree-sitter/tree-sitter-xdls/grammar.js`).
[
  "matches"
  "in"
] @keyword.operator

; The subjects of a refinement predicate, the value and its length, with the capture that other grammars give `self`
; and `this`.
[
  "it"
  "length"
] @variable.builtin

[
  "true"
  "false"
] @boolean
; endregion

; region Names
(primitive_type) @type.builtin

(root_decl    name: (identifier) @type)
(record_decl      name: (identifier) @type)
(trait_decl       name: (identifier) @type)
(extension_decl   name: (identifier) @type)
(type_alias_decl  name: (identifier) @type)

(type_ref (qualified_name (identifier) @type))

; A block name, such as `javaLib` in `root JavaLibrary { javaLib { ... } }`.
(body_block name: (identifier) @variable)

(property_decl name: (identifier) @property)

(package_decl name: (qualified_name (identifier) @namespace))
(import_decl  name: (qualified_name (identifier) @namespace))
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
; This pattern lists only the brackets of the grammar, since a query that names another token, such as `(`, fails
; to compile.
[
  "{" "}" "[" "]"
] @punctuation.bracket

[
  ":" "=" "." "?" "|" "&"
] @punctuation.delimiter
; endregion
