# The canonical format of the XDL languages (spec)

Status: normative, implemented, with the deviations that §1.2, §1.5, §2.4 and §5.3 state, the gap
in the checks that §1.3 states, and the open questions of §2.3 and §2.5.

This document specifies the canonical format of the schema language (`.xdls`) and of the
configuration language (`.xdl`), the rules that give the canonical form of a source. The canonical
form of a source is the text that `Formatter.format` gives for it, in the module `:xdl-format`
(`libs/format`). Every program of the repository that formats a source calls that function, or
`Formatter.formatOrFailure`, which gives the same text for a source that parses (§1.1).

The document states each rule of the format for a reader outside the code, with its reason and the
alternative it was chosen over where the repository records them. For a rule whose details a
declaration holds, it names the declaration. Where the code does not meet a rule today, the section
says so and names the `TODO` that marks the work. The syntax of the two languages is in the root
`README.md`. This document says how the formatter lays it out.

Two kinds of rules decide a layout. A braced block follows its source, and its line breaks are
the author's, whatever the width (§3). A list, a map, a union and the clauses of a declaration
follow the width (§4). In a block, a list, a map and a union, a trailing separator asks for one item
per line.

## 1. The contract

### 1.1 A source that does not parse

A source that does not parse is returned unchanged (`Formatter.format`). The alternative is to
format such a source as far as it parses. A formatter that changes a broken document is worse than
none. The language server reports the parse errors as diagnostics. For such a source, the result
equals the source, as it does for a source that is its own canonical form.

For a caller that has to tell the two apart, `Formatter.formatOrFailure` gives the first parse
error of such a source in place of a text, with its line and its column. `xdl-fmt` reports such a
source as a failure, in every mode. It writes nothing for the source, prints its parse error and
exits with `2` (`apps/xdl-fmt-cli/README.md`, "A document that does not parse"). A `--check`
that passed the source as formatted would let a broken document through CI, and `-w` cannot format
it.

### 1.2 Idempotence

Formatting the canonical form of a source leaves it unchanged, so `format(format(x))` equals
`format(x)` for every source `x`. Otherwise an editor that formats on save would change the
document again at the next save. `IdempotenceSpec` checks the rule over every valid scenario of
`:schema-fixtures` and `:data-fixtures`, and the comparison of the two platforms checks it on
Kotlin/JS (§7).

Two rules of the format exist for this one. Only the newlines between the items of a block count
for its form (§3.1). The multi-line form of a block or a union, and the broken form of a list, are
read again in the same form (§3.2, §4.1 and §4.2).

The code does not meet the rule today for an empty line between a comment and the first item of a
block. The first format prints it above the comment, and a second format drops it (§5.3). The
`TODO` of `bracedBlock` in `Blocks.kt` states the work.

### 1.3 Fidelity

The canonical form of a source parses to the AST of the source, apart from the locations of its
nodes. Every item is kept, in its order, and every `///` run is kept on the node it documents.
Idempotence does not imply it, since a printer that drops part of the syntax can still reach a
fixed point. A printer that writes `A & B { … }` as `A { … }` writes its own output the same way
again. The `//` comments are not in the AST, and §2.3 states where they are printed.

`FidelitySpec` checks the rule for each valid scenario of `:data-fixtures`. It compares the two
ASTs as `Dumper` writes them, with no locations. No test checks the rule for the schema language
today. The `TODO` in `FidelitySpec` states the work.

### 1.4 One width and one indentation, with no option

The canonical form is laid out for a width of 100 columns (`Formatter.DEFAULT_WIDTH`). Its
indentation is 2 spaces for each level (`INDENT` in `Doc.kt`). No program has an option for
either. `xdl-fmt` has none, and the language server reads none of the formatting options that a
client sends, such as a tab size. `Formatter.format` takes a `width`, and no program passes a value
other than the default.

A source then has one canonical form, whatever program formats it and whoever runs the program. A
file formatted in one author's editor is unchanged by another author's editor and by
`xdl-fmt --check` in CI. The alternative, a width or an indentation set for each project or each
user, would give one source several canonical forms.

### 1.5 The text

- Each line ends with a newline (`\n`). A `\r\n` of the source becomes `\n`, except inside a string
  that spans lines (§6.1). The code does not meet this today in a configuration, where each line of
  a `///` run keeps the `\r` of its `\r\n`. The `TODO` of `XdlPrinter.docComment` states the work.
- No line ends in a space or a tab, except a line inside a string that spans lines
  (`Renderer.render`).
- The indentation is made of spaces. A tab in the indentation of the source is replaced.
- The text ends with one newline (`finalize` in `Formatter.kt`). A source that holds no item and
  no comment, such as an empty source or one of empty lines, gives the empty text.

## 2. Comments

### 2.1 The comments come from the tokens

The `//` comments of both languages, and the `///` runs of the schema language, come from the
surface tokenization of the source, which `lexTokens` in `:xdl-schema` and `:xdl-data` gives
(`CommentTracker`). They do not come from the AST. A printer drains them in source order, as it
prints the items they stand between.

The tokenization holds every comment in source order, so no parser has a rule that attaches a `//`
comment to a node. The alternative is to attach each comment to a node in the parsers, so that the
AST holds it. The cost of the choice is that the placement of a comment is a rule of the printer.
A position where the printer drains no comment moves one (§2.4, §2.5).

### 2.2 The `///` runs

In the configuration language, a run is rendered from the AST, above the item it documents, as
`docs/specs/xdl-doc-comments.md` §4 states. `XdlPrinter.docComment` states the text of a rendered
line, so `///x` becomes `/// x`.

In the schema language, a run is a token of the comment tracker, as a `//` comment is. It is
printed as the source spells each of its lines, at the indentation of the item after it
(`emitCommentText` in `CommentTracker.kt`). So `///x` stays `///x`.

### 2.3 Where a comment is placed

A comment is printed between the same two items as in the source, in the same block, list, map or
union. Each comment is on a line of its own, at the indentation of the items it stands between:

- a comment before an item is printed above the item;
- a comment after the last item of a block, a list or a map is printed above its `}` or `]`
  (`closingComments` in `Blocks.kt`);
- a comment after the last section of a document is printed at its end, after an empty line
  (`withTrailingComments` in `Blocks.kt`).

A comment that follows code on its line is printed on a line of its own, above the next item or
the closing glyph. So `a 1 // note` in a block becomes `a 1`, with `// note` on the line below.
Whether such a comment should stay at the end of its line instead is an open question. The `TODO`
in `CommentTracker.flush` states that work.

A comment inside a block puts it in its multi-line form, and a comment inside a list or a map puts
it in its broken form (§4.1). So does a `///` run of a configuration (`blockFitsInline`,
`bracketGroup`).

### 2.4 Where the code does not meet §2.3

The code does not meet §2.3 today at four kinds of position, where the printer drains no comment.
A later drain prints the comment at another place:

- Inside an empty block, list or map. In a configuration, these are `{}`, a block with a head and
  no item, `[]` and `[:]`. In a schema, they are an empty record, an empty trait and an empty body
  block. The comment is printed after the construct. The `TODO`s in `XdlPrinter.anonymousBlock`,
  `namedBlock`, `listValue` and `mapValue`, and in `XdlsPrinter.recordDecl`, `traitDecl` and
  `bodyBlock`, state the work.
- Before the body block of a root or an extension, or in the header of the declaration. The comment
  is printed inside the body block, or after it when the body block is empty. The `TODO` of
  `XdlsPrinter.bodyBlockBraces` states the work.
- Between two branches of a union that does not take its multi-line form (§4.2). The comment is
  printed after the type alias, above the next declaration or at the end of the document. The
  `TODO` of `XdlsPrinter.isMultiLineUnion` states the work.
- Between two imports. The comment is printed after the last import, above the first declaration
  or at the end of the document. The `TODO` in `XdlsPrinter.print` states the work.

### 2.5 An open question: a comment inside an item

At some places inside an item, the source may have a line break where the canonical form has none,
such as between the name and the value of a property. Where a comment written there goes is not
decided. No spec orders a `//` comment and a `///` run before one item either. Today the printer
places them as follows:

- In a configuration, a `//` line between a `///` run and its item is printed above the run. The
  printer renders a run right above its item (`XdlPrinter.docComment`). In a schema, both are
  tokens, and their order in the source is kept.
- In a configuration, a comment between the name and the value of a property is printed below the
  property. When the value is a block, a list or a map, the comment is printed inside it. Whether a
  newline may stand there at all is an open question of the language (root `README.md`,
  "Separators And Newlines"). The scenario "comment before a block value routes the record to the
  multi-line path" of `comments.yaml` asserts the block case.
- In a configuration, a comment after the `:` of a map entry is printed after the entry.
- In a schema, a comment after the `:` of a property is printed below the property. One after the
  `it in` of a refinement is printed inside its set. One in the header of a record or a trait,
  between its name and its `{` or in its `with` clause, is printed inside the body. One after the
  `=` of a type alias is printed after the alias, above the next declaration.

The question is whether such a comment is printed above its item, inside its value or below it. It
is also in which order a `//` line and a `///` run before one item are printed.

## 3. Blocks: the shape of the source

### 3.1 The inline form and the multi-line form

A braced block has two forms. In its inline form, the head, the `{`, the items and the `}` are on
one line, with one space between two of them. In its multi-line form, each item is on a line of its
own, one level deeper than the head. The `}` is on a line of its own. In a configuration, the
blocks are a top-level body and a block at a value position, with a head or without one. In a
schema, they are a record, a trait, a body block, and the braces of a root or an extension around
its body block.

A block written on one line of the source takes its inline form. A newline after its `{`, between
two of its items or before its `}` puts it in its multi-line form (`blockFitsInline` in
`Blocks.kt`). So do a `,` after its last item (§3.2) and a comment before its `}` (§2.3). The width
does not change the form. An inline block stays on one line past the width, and a multi-line block
of one short item stays multi-line. A list or a map inside an inline block still follows the width
(§4.1), so it can break inside the line of the block (`inlineBracedBlock`).

Whether a short block reads better on one line is the author's call, which the width cannot infer.
With the form taken from the source, a block keeps its layout when a name or a value in it grows
past the width. An edit then changes only the lines it touches. The alternative is to lay out a
block by the width, as a list is laid out (§4.1). A block would then be on one line when it fits,
and have one item per line otherwise.

Only the gaps between the items of a block are read. A newline inside an item, such as in a nested
block or a list, does not count. So the scenario "single-line outer record wrapping a multi-line
child keeps the ragged shape" of `xdl.yaml` keeps its source. The alternative, reading every
newline between the `{` and the `}`, would break idempotence (§1.2). A first format can put an
inner block in its multi-line form. Its new line breaks would then put the block around it in its
multi-line form at a second format.

### 3.2 Commas

A comma in a block is an optional separator (root `README.md`, "Properties" and "Separators And
Newlines"). The canonical form of a block holds no comma. A comma after the last item puts the
block in its multi-line form, in both languages.

So in each construct that lists items, a trailing separator asks for the multi-line form: a `,` in
a list, a map or a set (§4.1), a `|` in a union (§4.2), and a `,` in a block. The alternative is to
drop the trailing comma of a block as its other commas are dropped. The block
would then be the only such construct where a trailing separator does not ask for one item per
line. The multi-line form holds no comma, and its newlines keep it in that form at a second format.

### 3.3 Empty blocks

A block with no item has a fixed form, whatever its source. In a configuration, it is `{}` after
its head, if it has one. In a schema, an empty body block is `t {}`, and an empty record is
`record R {` with the `}` on the next line. An empty trait is its name with no braces, `trait T`,
which the schema language accepts.

## 4. Lists, maps, unions and clauses: the width

### 4.1 Lists, maps and sets

A list or a map of a configuration, and the set of a refinement, take their flat form, `[a, b]`,
when that form fits the rest of the line. Otherwise they take their broken form. In it, each item
is on a line of its own, one level deeper, and is followed by a `,`, the last item included. The
`]` is on a line of its own (`bracketGroup` in `Brackets.kt`). The line breaks of the source do
not count, so brackets written over several lines with no trailing `,` are joined when they fit.

A `,` after the last item puts them in their broken form at any width (root `README.md`, "List
Types"). With it, an author keeps on several lines brackets that would fit on one. The broken form
ends with that `,`, so a second format keeps it. A comment, or a `///` run in a configuration,
inside the brackets puts them in their broken form too (§2.3). An empty list is `[]`, and an empty
map is `[:]`.

### 4.2 Unions

A union is on one line when it fits, as in `type U = A | B`. Otherwise it breaks after each `|`,
and each branch after the first is on a line of its own, one level deeper than the alias.

A `|` after the last branch, or a `///` run on a branch, puts the union in its multi-line form at
any width (`XdlsPrinter.isMultiLineUnion`). In that form, the line of the alias ends with its `=`.
Each branch is on a line of its own, one level deeper, followed by a `|`. The last branch is
followed by a `|` only when the source has one there (`multiLineUnion` in `XdlsPrinter.kt`). A
union written over several lines with neither is joined when it fits.

### 4.3 The `with` and `for` clauses

The `with` and `for` clauses of a declaration are on the line of its header when they fit.
Otherwise they break after each `&`, and each name after the first is on a line of its own, one
level deeper (`separatedGroup` in `XdlsPrinter.kt`).

### 4.4 Refinements

A refinement, `Base where <predicate>`, is on one line when it fits. Otherwise its `where` clause
is on the next line, one level deeper. `XdlsPrinter.refinedType` states the predicates that put the
clause on the next line at any width, such as a set with a trailing `,`.

## 5. Empty lines

### 5.1 Between the sections of a document

Two top-level sections of a document are separated by one empty line, whatever the source holds
between them. In a schema, the sections are the `package` line, the imports together, and each
declaration. In a configuration, they are the top-level bodies (`XdlsPrinter.print`,
`XdlPrinter.print`). The comments after the last section follow one empty line (§2.3). The empty
lines at the start of a source are dropped.

### 5.2 Inside a block, and next to a comment

An empty line of the source is kept at the places below, and a run of empty lines is printed as
one:

- between two items of a braced block;
- between the `{` of a block and its first item or comment;
- next to a comment, in a block or at the top level, that is, between two comments, or between a
  comment and an item before or after it.

The format keeps them as part of the shape of the source, as it keeps the line breaks of a block
(§3.1). An empty line before the `}` of a block is dropped. Elsewhere, the format holds no empty
line but those of §5.1 and one between two comments. So there is none between two items of a list,
a map or a set, between two imports, or between two branches of a union.

### 5.3 Where the code does not meet the rules

- An empty line between a comment and the item after it is dropped, except before the first item
  of a block. So is an empty line between a `{` and a comment, and one between the last item of a
  block and a comment after it. The `TODO` of `CommentTracker.flushUntil` states the work.
- An empty line between a comment and the first item of a block is printed right after the `{`,
  above the comment. A second format drops it (§1.2). The `TODO` of `bracedBlock` in
  `Blocks.kt` states the work.
- An empty line after the `,` of an item is dropped, in both languages. The `TODO` of
  `blankLineBetween` in `SourceScan.kt` states the work.
- A schema that holds only comments starts with two empty lines. A configuration that holds only
  comments starts with its first comment. The `TODO` of `withTrailingComments` in `Blocks.kt`
  states the work.

## 6. Literals and tokens

### 6.1 Strings

A string is written as the source spells it, raw (`r"…"`) or regular, with its escapes
(`stringLexeme` in `Lexemes.kt`). So the form the author chose and the escapes are kept. The
alternative is to write the string again from its value, in a form the formatter chooses.

A string that spans lines is a raw string with a newline in it, or a regular string with an
escaped line break. It is written byte for byte. Its line breaks, a `\r` before one and the spaces
at the end of its lines are kept, and its lines get no indentation. Each of those bytes is part of
the value of the string. `Doc.Verbatim`, and `breakLine` in `Renderer.kt`, state how the renderer
keeps them. Such a string does not fit a flat layout. A list, a map or a `where` clause around it
then takes its broken form (`fits` in `Renderer.kt`).

### 6.2 Numbers

A float is written as the source spells it (`floatLexeme` in `Lexemes.kt`). So the notation the
author chose is kept. The alternative is to write the value again with `Double.toString`, which
changes the notation. On the JVM, `0.000001` becomes `1.0E-6`. `Double.toString` also differs
between the JVM and Kotlin/JS, which writes `1.0` as `1`. The copied text is the same on both
platforms.

An integer is written from its value, in decimal digits, so leading zeros are dropped, and `007`
becomes `7`. The lexers read an integer as a run of digits only (`scanNumber` in
`LiteralScanners`, in `:xdl-text`). Its value then gives back every other part of its spelling.

### 6.3 Other tokens

A boolean is `true` or `false`, a symbol is `:` and its text, and an identifier is spelled as in
the source. A qualified name is its segments joined with `.`, with no space, and the components of
a block head are joined with ` & ` (`headText` in `:xdl-data`). The printers set the spaces between
tokens:

- one space on each side of `=`, `|`, `&` and a comparison operator;
- one space after the `:` of a property declaration, a map type or a map entry, and none before
  it;
- no space around the `..` of a range, and none before the `?` of an optional property.

A newline that the configuration language accepts inside a head, after an `&` or between a
top-level head and its `{`, is dropped.

## 7. The checks

The tests of `:xdl-format` check the rules on the JVM:

- `UnparsableSourceSpec` checks §1.1, `IdempotenceSpec` checks §1.2, and `FidelitySpec` checks
  §1.3.
- Each file of `libs/format/src/jvmTest/resources/format-scenarios/` holds scenarios of a source
  and its canonical form. A golden spec of the module reads each file.
- `RawStringNewlineSpec` checks §6.1 for raw strings.

The formatter also runs on Kotlin/JS, in the playground, and the tests of the module run on the JVM
only. The playground's comparison of the two platforms, `js/playground/golden/diff-all.sh`,
compares the canonical form of its format cases on the JVM and on Kotlin/JS, byte for byte. It also
formats each case again on Kotlin/JS, for §1.2.

## 8. Related documents

- The root `README.md`, the syntax of both languages, in particular "Properties", "Separators And
  Newlines", "List Types" and "Raw Strings".
- `docs/specs/xdl-doc-comments.md`, the `///` runs of the configuration language: §3 for the item
  a run documents, and §4 for the part of the formatter.
- `docs/specs/effective-view.md` §3, which requires the effective view to be its own canonical
  form.
