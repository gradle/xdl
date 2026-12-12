// The tree-sitter grammar of the schema language, for editor tooling: highlighting, bracket matching and incremental
// reparsing. The root `README.md` specifies the language, and `ParserImpl` in `:xdl-schema` parses it. This grammar
// follows the structure of that parser, and does not validate a document (`docs/specs/tree-sitter-grammars.md` §1).
//
// For a change to the named nodes or the fields of a parse, see `docs/specs/tree-sitter-grammars.md` §2.

// The `closed` modifier of a root, a record, a trait and an extension (root `README.md`, "Nested Extensibility"). It
// stands after the `///` run of the declaration and before its keyword. A type alias takes none (`takesClosed` in
// `:xdl-schema`).
//
// Deliberate: `closed` is an anonymous node, with no field, and not a named node. A closed declaration then has the
// S-expression of the open one, as the AST of `:xdl-schema` holds the modifier as a flag of the declaration. The
// highlight queries capture the literal `"closed"`.
//
// After a union's `|`, a `closed` may be a branch named `closed` or this modifier. Where both readings parse the whole
// input, `prec.dynamic(1, …)` makes GLR keep the modifier, and the union ends at the `|` (see the `conflicts` note).
const closedModifier = optional(prec.dynamic(1, 'closed'));

module.exports = grammar({
  name: 'xdls',

  word: $ => $.identifier,

  // A `///` line is not an extra, but a `doc_comment` of the `repeat($.doc_comment)` slot before a declaration, a
  // property or a branch. Where no slot is open, a `///` line lexes as a `line_comment`, which matches it too.
  //
  // After `closed`, no slot is open, and the two sides read a `///` run differently. Here the run is a `line_comment`,
  // and the modifier applies to the declaration after it. The Kotlin parser reads the run as a doc comment. At the top
  // level, the run is then an error after `closed`, since the root `README.md`, "Names And Keywords", puts a `///` run
  // before `closed`. After a `|`, it documents the declaration after a branch named `closed`. Which reading is the
  // language's there is an open question, as for any structural keyword after a `|`.
  extras: $ => [/\s/, $.line_comment],

  conflicts: $ => [
    // After `it in`, a `[` starts a `set_membership_predicate`, and a literal a `range_membership_predicate`. GLR keeps
    // both parses from `it` to the token after `in`, since only the second parses `it` through `_predicate_subject`.
    [$.set_membership_predicate, $._predicate_subject],
    // After a union's `|`, a `///` run may start another `union_branch` or the next top-level declaration, since both
    // begin with `repeat($.doc_comment)`. GLR keeps both parses. A structural keyword after the run may name a branch,
    // since each segment of a `qualified_name` is a `_name`, or start a declaration. GLR keeps the parse that goes on
    // through the rest of the input. For example, `record` followed by `R { ... }` is a `record_decl`, and a type after
    // the run is a branch. In `type X = String | record` followed by a documented `trait for`, `record` is a branch,
    // and the `///` run documents the trait.
    //
    // The Kotlin parser reads the token after the keyword instead (`canStartBranchAfterDocs` in `:xdl-schema`). The two
    // differ where only the branch reading parses, as with `record` followed by `record R { ... }`. That is a branch
    // and a record here, and a declaration that fails in the Kotlin parser. Which reading is the language is an open
    // question of the root `README.md`, "Names And Keywords".
    //
    // After one branch and a trailing `|`, the declaration reading of `closed` depends on two rules. They are the
    // second arm of `union_type` and the dynamic precedence of `closedModifier`. With them, `type U = Int |` followed
    // by `closed root T { … }` or by `closed trait Y` is a one-branch union and a closed declaration, as in the Kotlin
    // parser. The nine other keywords need no precedence, since only one of the two readings parses the input.
    //
    // Where nothing that `closed` can modify follows it, the modifier reading fails, and `closed` is a branch here.
    // That is so at the end of input, before a `|`, before a plain identifier and before `type X = …`. The Kotlin
    // parser reads a branch too at the end of input and before a `|`. Before a name, a keyword included, it reads the
    // modifier and fails. For example, `type U = A | closed` followed by `type X = Int`, or by `closed root T { … }`,
    // is an error there.
    //
    // A branch named `closed` cannot stand right before a `root`, `record`, `trait` or `extension` declaration, since
    // both sides read `closed` there as the modifier. It can stand before another branch, as in
    // `type U = closed | Int`.
    [$.union_type],
  ],

  rules: {
    // region Declarations
    source_file: $ => seq(
      optional($.package_decl),
      repeat($.import_decl),
      repeat($._top_level_decl),
    ),

    package_decl: $ => seq('package', field('name', $.qualified_name)),
    import_decl: $ => seq('import', field('name', $.qualified_name)),

    _top_level_decl: $ => seq(
      repeat($.doc_comment),
      choice(
        $.root_decl,
        $.record_decl,
        $.trait_decl,
        $.extension_decl,
        $.type_alias_decl,
      ),
    ),

    root_decl: $ => seq(
      closedModifier,
      'root',
      field('name', $._name),
      optional(seq('with', field('traits', $.trait_list))),
      '{',
      field('body', $.body_block),
      '}',
    ),

    record_decl: $ => seq(
      closedModifier,
      'record',
      field('name', $._name),
      optional(seq('with', field('traits', $.trait_list))),
      '{',
      optional($._separator),
      optional($._property_decls),
      '}',
    ),

    trait_decl: $ => seq(
      closedModifier,
      'trait',
      field('name', $._name),
      optional(seq('{', optional($._separator), optional($._property_decls), '}')),
    ),

    extension_decl: $ => seq(
      closedModifier,
      'extension',
      field('name', $._name),
      optional(seq('with', field('traits', $.trait_list))),
      'for',
      field('targets', $.trait_list),
      '{',
      field('body', $.body_block),
      '}',
    ),

    type_alias_decl: $ => seq(
      'type',
      field('name', $._name),
      '=',
      field('type', $._alias_rhs),
    ),

    trait_list: $ => seq($.type_ref, repeat(seq('&', $.type_ref))),

    body_block: $ => seq(
      field('name', $._name),
      '{',
      optional($._separator),
      optional($._property_decls),
      '}',
    ),
    // endregion

    // region Property lists
    // The declarations of a braced property list, where a comma is an optional separator, as in the Kotlin parser
    // (`parsePropertyList` in `:xdl-schema`). `_separator` is only a run of commas, since a newline is an extra here. A
    // run of commas belongs to the declaration before it, or before the first declaration to the
    // `optional($._separator)` of the rule that holds the list. Each comma then has one parse.
    _property_decls: $ => repeat1(seq($.property_decl, optional($._separator))),

    _separator: $ => repeat1(','),

    // A comma may stand between the `///` run and the name, as in the Kotlin parser (`parsePropertyDecl` in
    // `:xdl-schema`).
    //
    // Deliberate: the separator after the run is in an arm of its own, which requires a `///` run, and not an
    // `optional($._separator)` before every declaration. With no run, that separator would overlap the separator of
    // `_property_decls` after the declaration before it, a conflict that `tree-sitter generate` rejects.
    property_decl: $ => choice(
      seq(
        repeat1($.doc_comment),
        optional($._separator),
        field('name', $._name),
        ':',
        field('type', $._atom_type),
        optional(field('optional', '?')),
        optional(seq('=', field('default', $._literal))),
      ),
      seq(
        field('name', $._name),
        ':',
        field('type', $._atom_type),
        optional(field('optional', '?')),
        optional(seq('=', field('default', $._literal))),
      ),
    ),
    // endregion

    // region Types
    _alias_rhs: $ => choice($.union_type, $.refined_type, $._atom_type),

    // A refinement type (root `README.md`, "Refinement Types", and `RefinedType` in `:xdl-schema`). The refinement
    // keywords `where`, `it`, `matches`, `length` and `in` are keywords only inside a refinement, by the keyword
    // extraction of `word`, and identifiers elsewhere.
    refined_type: $ => seq(
      field('base', $._atom_type),
      'where',
      field('predicate', $._predicate),
    ),

    _predicate: $ => choice(
      $.matches_predicate,
      $.range_membership_predicate,
      $.set_membership_predicate,
      $.comparison_predicate,
    ),

    matches_predicate: $ => seq('it', 'matches', field('pattern', $._string_value)),

    // The forms `it in N..M` and `length in N..M` differ only in their subject, an anonymous node that the
    // S-expression omits.
    range_membership_predicate: $ => seq(
      $._predicate_subject,
      'in',
      field('lo', $._literal),
      '..',
      field('hi', $._literal),
    ),

    // A set, `it in [ … ]`, whose `it in` a `range_membership_predicate` starts with too (see the first entry of
    // `conflicts`).
    set_membership_predicate: $ => seq(
      'it',
      'in',
      '[',
      optional(seq($._literal, repeat(seq(',', $._literal)), optional(','))),
      ']',
    ),

    comparison_predicate: $ => seq(
      $._predicate_subject,
      $._comparison_op,
      field('value', $._literal),
    ),

    // The subject of a predicate, the value (`it`) or the length of a `String` (`length`). Both are refinement keywords
    // (see `refined_type`).
    _predicate_subject: $ => choice('it', 'length'),

    _comparison_op: $ => choice('==', '!=', '<', '<=', '>', '>='),

    _string_value: $ => choice($.string_literal, $.raw_string_literal),

    // A union, in the type of an alias. It has two branches or more and an optional trailing `|`, or one branch and a
    // trailing `|` (root `README.md`, "Java Library With Dependencies"). The second arm is what the Kotlin parser makes
    // of a trailing `|` before a declaration or the end of input (`parseAliasRhs` in `:xdl-schema`). The first arm
    // cannot hold it, since its `repeat1` requires a second branch.
    //
    // A `|` always gives a `union_type`. One branch with no `|` and no `///` run is the bare type, as in the Kotlin
    // parser. The two differ at one branch with a `///` run and no `|`. The Kotlin parser makes it a one-branch union
    // (`UnionType` in `:xdl-schema`). Here `type X =` followed by a `///` run and `Int` is a `MISSING "|"` error.
    // Whether a `///` run there documents a branch, and so makes a union, is an open question, since no spec says.
    //
    // Deliberate: the `[$.union_type]` conflict resolves a trailing `|` before a `doc_comment`, through GLR, in place
    // of `prec.right`. With `prec.right`, the union reads the `///` run of a declaration after a trailing `|` as
    // the start of a branch. The declaration then fails (see the `conflicts` note).
    union_type: $ => choice(
      seq($.union_branch, repeat1(seq('|', $.union_branch)), optional('|')),
      seq($.union_branch, '|'),
    ),

    union_branch: $ => seq(repeat($.doc_comment), $._atom_type),

    _atom_type: $ => choice(
      $.primitive_type,
      $.list_type,
      $.map_type,
      $.type_ref,
    ),

    primitive_type: $ => choice('Bool', 'Int', 'Float', 'String', 'Symbol'),

    list_type: $ => seq('[', field('element', $._atom_type), ']'),

    map_type: $ => seq('[', field('key', $._atom_type), ':', field('value', $._atom_type), ']'),

    type_ref: $ => $.qualified_name,

    qualified_name: $ => seq($._name, repeat(seq('.', $._name))),
    // endregion

    // region Literals
    _literal: $ => choice(
      $.bool_literal,
      $.int_literal,
      $.float_literal,
      $.string_literal,
      $.raw_string_literal,
      $.symbol_literal,
    ),

    bool_literal: $ => choice('true', 'false'),
    int_literal: $ => /[0-9]+/,
    float_literal: $ => /[0-9]+\.[0-9]+/,

    // TODO: Read a `//` in a regular string as text of the string. Today a `line_comment` may stand between two tokens
    // of the string, as any extra may. Right after the `"` or an escape, past any spaces, it is the longer match, since
    // it runs to the end of the line. For example, `"// x"`, `" // x"` and `"a\n// x"` are errors here. The Kotlin
    // lexers read each as a string (`LiteralScanners.scanString` in `:xdl-text`).
    string_literal: $ => seq(
      '"',
      repeat(choice(
        $.escape_sequence,
        /[^"\\\n]+/,
      )),
      '"',
    ),

    // A regular string with a `\` at the end of a line is an error here. The Kotlin lexers accept it, since they decode
    // a `\` before any character, a newline included (`LiteralScanners.scanString` in `:xdl-text`). Which reading is
    // the language is an open question, since no spec states the escapes of a regular string.
    escape_sequence: $ => token.immediate(seq('\\', /./)),

    // A raw string (root `README.md`, "Raw Strings"). No whitespace stands between the `r` and the `"`, as in the
    // Kotlin lexers, since `token()` makes the literal one token. The first `"` after the opener ends it
    // (`LiteralScanners.scanRawString` in `:xdl-text`).
    raw_string_literal: $ => token(seq('r"', /[^"]*/, '"')),

    // A symbol (root `README.md`, "Symbol"). No whitespace stands after the `:`, since `token()` makes the symbol one
    // token. Where no symbol may stand, as after the name of a property, the lexer reads `:Int` as a `:` and a name.
    // For example, `a:Int` is the property `a: Int` here, and `[String:Int]` the map type `[String: Int]`. The Kotlin
    // lexer reads the symbol `:Int` in both, and the parser then rejects the document. Whether the language requires a
    // space after such a `:` is an open question. The root `README.md` writes one in every example, and states no rule.
    symbol_literal: $ => token(seq(':', /[a-zA-Z_][a-zA-Z0-9_.\-]*/)),
    // endregion

    // region Names
    // A name, which may be a structural keyword (root `README.md`, "Names And Keywords"), as in the Kotlin parser
    // (`isStructuralKeyword` in `:xdl-schema`). With `word`, the lexer reads a keyword only where it may stand. At each
    // name position except after a union's `|` (see the `conflicts` note), a keyword can only be that name.
    //
    // Deliberate: this rule aliases a keyword at a name position to `identifier`, and gives it no node of its own.
    // Every `name: (identifier)` query then matches a name, whatever its spelling. The keyword stays an anonymous child
    // of the `identifier`, which a query of the literal, such as `"closed"`, matches too.
    //
    // The Kotlin parser rejects the seven reserved names, `Bool`, `Int`, `Float`, `String`, `Symbol`, `true` and
    // `false`, at a name position. This grammar reads one there as an `identifier` (`record Int {}`), through the same
    // keyword extraction. Accepting such a document is not a deviation (`docs/specs/tree-sitter-grammars.md` §1.2).
    _name: $ => choice($.identifier, alias($._contextual_keyword, $.identifier)),

    _contextual_keyword: $ => choice(
      'package', 'import', 'root', 'record', 'trait', 'extension', 'type', 'with', 'for',
      'closed',
    ),

    // The identifier class of the schema language (root `README.md`, "Names And Keywords"), which `isIdentStart` and
    // `isIdentCont` in `Lexer.kt` of `:xdl-schema` spell too.
    identifier: $ => /[a-zA-Z_][a-zA-Z0-9_]*/,
    // endregion

    // region Comments
    line_comment: $ => token(seq('//', /[^\n]*/)),

    // Deliberate: a token is one line, where the Kotlin lexers read a run of lines as one token
    // (`LiteralScanners.scanDocComment` in `:xdl-text`). `tree-sitter/tree-sitter-xdls/queries/injections.scm` joins
    // the `doc_comment` tokens into one markdown document. In a token of several lines, the `///` of each later line
    // would stay in that document. It would break the fenced code blocks, the headings and the lists there.
    //
    // Deliberate: the token takes the newline after its line. A token then ends at column 0 of the next line, and the
    // joined document has a line break between two lines. Without it, the markdown parser reads the lines as one, with
    // no fenced code block, heading or list.
    //
    // `prec(1, …)` makes a `///` line at the end of input a `doc_comment`, where `line_comment` matches the same
    // characters. Before a newline, `doc_comment` is the longer match.
    doc_comment: $ => token(prec(1, /\/\/\/[^\n]*\n?/)),
    // endregion
  },
});
