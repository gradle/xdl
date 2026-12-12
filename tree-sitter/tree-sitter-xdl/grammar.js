// The tree-sitter grammar of the configuration language, for editor tooling: highlighting, bracket matching and
// incremental reparsing. The root `README.md` specifies the language, and `ParserImpl` in `:xdl-data` parses it. This
// grammar follows the structure of that parser, and does not validate a document
// (`docs/specs/tree-sitter-grammars.md` §1).
//
// For a change to the named nodes or the fields of a parse, see `docs/specs/tree-sitter-grammars.md` §2.
module.exports = grammar({
  name: 'xdl',

  word: $ => $.identifier,

  // A newline is not an extra but the token `_newline`. It is a separator inside braces and brackets, as in the Kotlin
  // parser (`consumeSeparators` in `:xdl-data`). Outside them, a rule names `_newline` where a newline may stand, as
  // `source_file` does.
  //
  // A `///` line is not an extra either, but a `doc_comment` of a `repeat1($.doc_comment)` slot. Such a slot stands
  // before each item of `docs/specs/xdl-doc-comments.md` §3: a top-level body, a property assignment, a map entry
  // and a list element. Where no slot is open, a `///` line lexes as a `line_comment`, which matches it too. For a
  // `///` run after an item on its line, see the `TODO`s of `_property_list`, `_element_list` and `_entry_list`.
  //
  // Two `///` runs may stand before one item, with a blank line or a `//` line between them. This grammar reads the
  // first as the doc comment of the item and the second as a `line_comment`. The Kotlin parser rejects the second
  // (`collectDocComment` in `:xdl-data`). Which is the language is an open question of §3.
  extras: $ => [/[ \t\r]/, $.line_comment],

  rules: {
    // region Blocks
    // Deliberate: each newline slot is a `repeat($._newline)`, and not an `optional($._newline)`. An extra between two
    // newlines splits their run into two `_newline` tokens. Such an extra is a `//` comment, or a space, a tab or a
    // `\r` on a blank line.
    source_file: $ => seq(
      repeat($._newline),
      repeat(seq($._top_level_body, repeat($._newline))),
    ),

    // The `doc_comment` nodes are siblings of the `named_block` in `source_file`, since the rule is hidden, as
    // `_top_level_decl` of `tree-sitter/tree-sitter-xdls/grammar.js` is.
    //
    // The `repeat($._newline)` after the run takes the newlines that the `doc_comment` tokens do not take. They are the
    // newlines of a `//` comment line or of a blank line between the run and the body. The Kotlin parser skips newlines
    // there too (`parseFile` in `:xdl-data`).
    //
    // Deliberate: the newlines after the run are in an arm of their own, which requires a `///` run, and not a
    // `repeat($._newline)` before every body. With no run, that repeat would overlap the newlines that `source_file`
    // takes after the body before it, a conflict that `tree-sitter generate` rejects.
    //
    // TODO: Accept a newline between the head of a top-level body and its `{` (root `README.md`,
    // "Separators And Newlines"). Today `foo` and `{}` on two lines are an error here, since `named_block`, which a
    // value position shares, has no newline there. The Kotlin parser accepts the newline, except at a later body whose
    // head is one bare name (`parseFile` in `:xdl-data`).
    _top_level_body: $ => choice(
      seq(repeat1($.doc_comment), repeat($._newline), $.named_block),
      $.named_block,
    ),

    // A block with a head, a top-level body or a typed record at a value position. Both are a `NamedBlock` in the AST
    // of `:xdl-data`. A query matches one or the other by its parent node.
    //
    // A `///` run before the value of a property or of a map entry is not a doc comment. The doc slots of a top-level
    // body and of a list element are in `_top_level_body` and `_list_element`, and not in this rule. The run lexes as
    // a `line_comment`, and the newline after it is an error at that position. The Kotlin parser rejects the run there
    // too (`rejectStrayDocComment` in `:xdl-data`).
    named_block: $ => seq(
      field('name', $.scope_expr),
      '{',
      optional($._separator),
      optional($._property_list),
      '}',
    ),

    anonymous_block: $ => seq(
      '{',
      optional($._separator),
      optional($._property_list),
      '}',
    ),

    // The `optional($._separator)` after the `{` of a block takes the separators before the first assignment.
    //
    // TODO: Accept two property assignments with no separator between them (root `README.md`,
    // "Separators And Newlines"). Today `x { a 1 b 2 }` is an error here, where the Kotlin parser reads it as
    // `x { a 1, b 2 }`.
    //
    // TODO: Attach a `///` run that follows an assignment on its line, with no comma between them, to the next
    // assignment (`docs/specs/xdl-doc-comments.md` §3). The Kotlin parser does so. Today the run lexes as a
    // `line_comment` there.
    _property_list: $ => seq(
      $.property_assignment,
      repeat(seq($._separator, $.property_assignment)),
      optional($._separator),
    ),

    // See `consumeSeparators` in `:xdl-data`.
    _separator: $ => repeat1(choice(',', $._newline)),

    // The `///` run (`docs/specs/xdl-doc-comments.md` §3) is in this rule, and not in a hidden rule as in
    // `_list_element`, since an assignment stands only in `_property_list`.
    //
    // No newline stands between the name and the value here, where the Kotlin parser accepts one
    // (`parsePropertyAssignment` in `:xdl-data`). Which is the language is an open question of the root `README.md`,
    // "Separators And Newlines".
    //
    // A separator may stand between the run and the name, as in the Kotlin parser (`parsePropertyList` in `:xdl-data`).
    // It may be a comma, a blank line or a `//` comment line. It is a `_separator`, and not a `_newline` as in
    // `_top_level_body`, since `parsePropertyList` skips commas there too.
    //
    // Deliberate: the separator after the run is in an arm of its own, which requires a `///` run, and not an
    // `optional($._separator)` before every assignment. With no run, that separator would overlap the separator that
    // `_property_list` takes before every assignment but the first, a conflict that `tree-sitter generate` rejects. The
    // newlines after the run of `_top_level_body` are in an arm of their own for the same reason.
    property_assignment: $ => choice(
      seq(
        repeat1($.doc_comment),
        optional($._separator),
        field('name', $.identifier),
        field('value', $._value),
      ),
      seq(
        field('name', $.identifier),
        field('value', $._value),
      ),
    ),
    // endregion

    // region Block heads
    // A block head (`NamedBlock.head` in `:xdl-data`). The components are children of this node, as the traits are of
    // `trait_list` in `tree-sitter/tree-sitter-xdls/grammar.js`, and not a repeated field. For the newline after an
    // `&`, see the root `README.md`, "Separators And Newlines".
    //
    // A component may be qualified (`a.Dep`, `docs/specs/defaults-as-typed-data.md` §3.1), as a `qualified_name`, the
    // node name of `tree-sitter-xdls`.
    //
    // Deliberate: a component of one segment is an `identifier`, and not a `qualified_name` of one segment. A query
    // that matches an `identifier` child of `scope_expr`, as the highlight queries do, then matches each component of
    // one segment.
    //
    // TODO: Accept a comment line, or a blank line holding a space, a tab or a `\r`, after an `&` (root `README.md`,
    // "Separators And Newlines"). Today the rule takes one `_newline` there, which such a line splits in two. For
    // example, `a &`, `// c` and `b {}` on three lines are an error here, and the Kotlin parser accepts them
    // (`parseHead` in `:xdl-data`).
    scope_expr: $ => seq($._scope_name, repeat(seq('&', optional($._newline), $._scope_name))),

    _scope_name: $ => choice($.identifier, $.qualified_name),

    qualified_name: $ => seq($.identifier, repeat1(seq('.', $.identifier))),
    // endregion

    // region Values
    _value: $ => choice(
      $.bool_literal,
      $.int_literal,
      $.float_literal,
      $.string_literal,
      $.raw_string_literal,
      $.symbol_literal,
      $.list_value,
      $.map_value,
      $.anonymous_block,
      $.named_block,            // typed record at value position
    ),

    list_value: $ => seq(
      '[',
      optional($._separator),
      optional($._element_list),
      ']',
    ),

    // TODO: Attach a `///` run after an element on its line, with no comma after the element, to the next element
    // (`docs/specs/xdl-doc-comments.md` §3). Today the run lexes as a `line_comment` there. The Kotlin parser fails
    // there with `expected ']'` (see its `TODO` in `parseListOrMap` in `:xdl-data`).
    _element_list: $ => seq(
      $._list_element,
      repeat(seq($._separator, $._list_element)),
      optional($._separator),
    ),

    // The `doc_comment` nodes are siblings of the node of the element, since the rule is hidden. In the AST, the
    // element holds the run (`Value.docComment` in `:xdl-data`). The run is not in `_value`, which is also the value of
    // a property and of a map entry, where no run stands.
    //
    // A separator may stand between the run and the element, as in the Kotlin parser (`parseListOrMap` in `:xdl-data`).
    // It is in an arm of its own, which requires a `///` run, as in `property_assignment`. The reason is the same, with
    // the separators of `_element_list`.
    _list_element: $ => choice(
      seq(repeat1($.doc_comment), optional($._separator), $._value),
      $._value,
    ),

    // The empty map `[:]` is not the empty list `[]` (root `README.md`, "Map Types"). Separators may stand around its
    // `:`, as in the Kotlin parser (`parseListOrMap` in `:xdl-data`).
    map_value: $ => choice(
      seq('[', optional($._separator), ':', optional($._separator), ']'),
      seq('[', optional($._separator), $._entry_list, ']'),
    ),

    // TODO: Attach a `///` run after an entry on its line, with no comma after the entry, to the next entry
    // (`docs/specs/xdl-doc-comments.md` §3). Today the run lexes as a `line_comment` there. The Kotlin parser fails
    // there with `expected ']'` (see its `TODO` in `parseListOrMap` in `:xdl-data`).
    _entry_list: $ => seq(
      $.map_entry,
      repeat(seq($._separator, $.map_entry)),
      optional($._separator),
    ),

    // The `///` run (`docs/specs/xdl-doc-comments.md` §3) and the separator after it are in this rule, as in
    // `property_assignment`, and for the same reasons.
    //
    // No separator stands after the `:` here, where the Kotlin parser accepts a newline or a comma (`parseListOrMap` in
    // `:xdl-data`). Which is the language is an open question of the root `README.md`, "Separators And Newlines".
    map_entry: $ => choice(
      seq(
        repeat1($.doc_comment),
        optional($._separator),
        field('key', $._map_key),
        ':',
        field('value', $._value),
      ),
      seq(
        field('key', $._map_key),
        ':',
        field('value', $._value),
      ),
    ),

    // A map key, as in the Kotlin parser (`parseMapKey` in `:xdl-data`). The grammar accepts a compound key, since the
    // key type of a map, not the syntax, sets which keys it accepts (root `README.md`, "Map Types").
    //
    // A bare identifier is a value only here (`docs/specs/composable-defaults-spec.md` §6.2), since `_value` has no
    // `identifier_value`. As a list element or as the value of a property, it is an error, as in the Kotlin parser.
    //
    // No `conflicts` are declared in this grammar. A map key is followed by its `:`, and a list element is not. With
    // one token of lookahead after a value, the parse table then has no conflict between the two. With a separator
    // between a key and its `:`, the two would be in conflict, since a separator may also stand after a list element.
    _map_key: $ => choice(
      $.identifier_value,
      $._value,
    ),

    identifier_value: $ => $.identifier,
    // endregion

    // region Literals
    bool_literal: $ => choice('true', 'false'),
    int_literal:  $ => /[0-9]+/,
    float_literal: $ => /[0-9]+\.[0-9]+/,

    // TODO: Read a `//` in a regular string as text of the string. Today a `line_comment` may stand between two tokens
    // of the string, as any extra may. Right after the `"` or an escape, past any spaces, it is the longer match. For
    // example, `"// x"` is an error here, where the Kotlin lexer reads a string (`LiteralScanners.scanString` in
    // `:xdl-text`).
    string_literal: $ => seq(
      '"',
      repeat(choice($.escape_sequence, /[^"\\\n]+/)),
      '"',
    ),

    // See `escape_sequence` in `tree-sitter/tree-sitter-xdls/grammar.js`, which states how the Kotlin lexers differ.
    escape_sequence: $ => token.immediate(seq('\\', /./)),

    // See `raw_string_literal` in `tree-sitter/tree-sitter-xdls/grammar.js`.
    raw_string_literal: $ => token(seq('r"', /[^"]*/, '"')),

    // See `symbol_literal` in `tree-sitter/tree-sitter-xdls/grammar.js`.
    symbol_literal: $ => token(seq(':', /[a-zA-Z_][a-zA-Z0-9_.\-]*/)),
    // endregion

    // region Names
    // The identifier class of the configuration language (root `README.md`, "Names And Keywords"). `isIdentCont` in
    // `Lexer.kt` of `:xdl-data` spells the same class.
    identifier: $ => /[a-zA-Z_][a-zA-Z0-9_\-]*/,
    // endregion

    // region Comments and newlines
    // A `//` comment, which matches a `///` line too (see `doc_comment`).
    line_comment: $ => token(seq('//', /[^\n]*/)),

    // `doc_comment` in `tree-sitter/tree-sitter-xdls/grammar.js` gives the reasons for this token.
    //
    // A newline is a token in this grammar. The token takes the newline that ends its line, so that no `_newline`
    // follows it. In the Kotlin lexer, no newline token follows a run either, since `LiteralScanners.scanDocComment`
    // in `:xdl-text` resumes past the newline. Only a further newline, such as that of a blank line, is a `_separator`
    // or a `_newline`.
    doc_comment: $ => token(prec(1, /\/\/\/[^\n]*\n?/)),

    _newline: $ => /\n+/,
    // endregion
  },
});
