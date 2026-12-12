# Doc references in the schema language (spec)

**Status: implemented, except §6's configuration-side docs. The code deviates from the spec where
a section says so: the kind of an alias of a refinement or a union alias (§3), the candidates after
a kind prefix (§3 and §5), the accessor of a quotation slot typed by a transparent alias (§5), and,
in the language server, the sanitizer, the link of a reference before a `:` and the completion of a
shape typed whole (§5). §10.2 holds an open question.**

`///` doc comments are Markdown (`README.md`, "Documentation"). This spec gives them a way to
name another declaration, such as a root, a record, an extension, a trait, an alias, a property or
a union branch, so that the tooling can *resolve* the name. The language server navigates to it,
and the Java that `xdl-plugins` generates carries it as a javadoc reference to the escaped
Java name, with the author's text kept. How the generator writes a `///` doc comment into the
generated Java is §10.

## 1. Motivation

It is already written in the gallery:

```schema
/// Part of a [FooRoot].
record Bar {
  /// Now that's a mysterious thing.
  baz: BazNotation
}
```

Before this spec, `[FooRoot]` was a CommonMark *shortcut reference* with no definition. It was
literal text wherever a schema's docs render, and the generator escaped it as `\[FooRoot]`, since
javadoc would read it as a link to a Java element that does not exist (§10.2). Every tool rendered
the words, and none of them knew that they name something. This spec makes the name mean what the
author meant: a link to `FooRoot`, in the editor and in the generated Java.

Two constraints shape the design. First, a schema name is not always a legal Java name:
`JavaNames.javaName` in `:xdl-conventions` escapes `for` to `for_` and `record` to `record_`. The
generated Java is the only place where the escape shows, and a reference must not bring it into
the prose: `[package]` must not read "package_" there. Second, a doc must never break a build. An
unresolved reference is a warning at the reference, and never a failure of the registry build or
of codegen.

## 2. Syntax

Inside a `///` doc comment, outside inline code spans and fenced code blocks (the span rules of
CommonMark, which `DocMarkdownSpans` reads, §4), a **reference** is one of:

| form | meaning |
|---|---|
| `[Name]` | shortcut reference: the display text is the reference |
| `[display text][Name]` | two-part reference: arbitrary display text, explicit target |

where `Name` is `[Kind:]Path`: an optional **kind prefix** (`root` or `extension`, followed by
`:` with no whitespace) and a dotted path of xdls identifiers, `Segment(.Segment)*`, with the
schema lexer's identifier class (`[a-zA-Z_][a-zA-Z0-9_]*`; a primitive type name such as `Int` is
admitted as a segment, because the reference grammar is this spec's, not the parser's, and a union
branch may be primitive). The last segment may instead be a **shape**, `[]` or `[:]` (xdl's own
empty-list and empty-map spellings), which is how a union's list or map branch is named (§7.11);
nothing may follow one, a branch having no members, so `[U.[].x]` is prose. A `[` preceded by a backslash is an
author's escape and opens no reference; a `[` preceded by `!` is an image. The scanner reads an
escaped `!` as an image marker too, where CommonMark reads it as prose (the `TODO` in
`DocReferenceScanner.matchAt`). Whitespace inside the brackets disqualifies the form (it is then
ordinary text, e.g. `[not a ref]`).

**Not references**: an inline link, `[Label](URL)` or `[Label](<URL>)`, an image, `![alt](src)`,
and an autolink, `<https://…>`. With them, an author links a URL (§7.5). CommonMark and javadoc
read them alike, and the generator copies them as written (§10.2). The language server renders
them after its sanitizer, which shows some of them as text (§5).

A shape carries brackets of its own, which CommonMark reads consistently either way. A link label
may hold no unescaped bracket, so a shortcut `[U.[]]` is never a CommonMark link and renders
literally, which is the ordinary unresolved-reference fallback. But link text may hold balanced
ones, so every form the tooling emits (`[U.[]](file://…)`, `[U.[]][U_.ListValue]`) is valid
CommonMark and valid JEP 467.

`Name` addresses, per its shape (§3 decides which decl a prefix denotes):

| written | addresses |
|---|---|
| `[Decl]` | a top-level declaration: root, record, extension, trait, type alias (union, refinement or transparent) |
| `[pkg.sub.Decl]` | the same, absolutely qualified |
| `[Decl.prop]` | property `prop` of a property-bearing decl, declared in its body or supplied by a trait it carries |
| `[prop]` | the same, from inside `Decl`'s own docs (the doc on `Decl` itself, or on one of its properties) |
| `[Union.Branch]` | a branch of a union alias addressed by name: a primitive by its kind (`[Baz.String]`), a record by its own simple name, a refinement alias by the name it was written as. Every such name is unique within a union by language rule |
| `[Union.[]]`, `[Union.[:]]` | the union's list / map branch, by shape, the only handle of a branch that carries no name (§7.11). A bare `[[]]` reaches it from inside the alias's own docs, like any other bare member |
| `[root:Name]`, `[extension:Name]` | a root or an extension by its declared name or its **block name**, as in `[root:javaLib]` and `[extension:hotReload]`. It is the only way to reach a block name (§7.6), and no other kind takes a prefix |

The kind prefix is resolution syntax, not prose: a resolved `[extension:hotReload]` displays as
`hotReload` in every rendering (§5), while `[text][extension:hotReload]` keeps the author's text.
Rustdoc's intra-doc disambiguators (`[struct@Foo]`) are the prior art; `:` rather than `@` because
`@` is javadoc's tag marker on the facade. Only these two kinds take a prefix (§7.6).

Exactly one member segment is allowed after the declaration: `[Decl.prop.sub]` does not resolve
(name the property's type instead). A dotted name is read **declaration-first**: the whole name is
tried as a declaration qname; failing that, the last segment is the member and the prefix the
declaration. This makes `[a.b]` unambiguous by precedence even in the contrived case where a
package `a` holds a decl `b` and a decl `a` in scope has a member `b` (the package wins).

## 3. Resolution

Resolution mirrors the language's own rule for names in schemas (`RegistryBuilder`, R5): a
single-part declaration name resolves in the referencing document's **own package first, then each
of its imports**; a match in two imported packages is ambiguous; a multi-part name resolves
**absolutely**. The referencing document is the one the doc comment sits in, so its `package` and
`import`s are the scope, exactly as for a `TypeRef` on the same line.

A bare member name `[prop]` resolves against the **enclosing declaration** only: the decl the doc
is attached to, or the decl whose property the doc is attached to. Union-branch docs (a `///` on a
`String |` line) count as inside the alias for `[Branch]`. A bare name that is both a member of the
enclosing decl and a declaration in scope is the member (the nearer scope wins, and a property is
what an author inside a body most plausibly means); write the qualified form to reach the decl.

A prefixed name resolves in that kind's namespace only. A declared name resolves by the same
package and import rule, and a bare name never consults block names. The **declared name is tried
first, then the block name**, so `[root:JavaLibrary]` and `[root:javaLib]` name the same root. A
block name is not qualified by a package, so it is looked up among every declaration of its kind in
the registry, and several declarations can share one. Two extensions can declare one block name,
which collides only where both apply to one scope (`docs/specs/extension-targets.md` §3.4). Several
roots can declare one block name, a shared block name, in one package or in several
(`docs/specs/root-block-names.md` §1.2). Either way, `[extension:hotReload]` or `[root:app]` is then
ambiguous. The warning names every declarer, and the declared name of each one resolves. A block
name is a single identifier, so `[root:a.app]` is never read as a qualified block name.

Declared names are one namespace per registry, since the registry build rejects a duplicate qname
across kinds. So a prefix never has to choose between two declarations of one qname. To reach a
declaration that a member of the enclosing declaration shadows, write it qualified by its package,
since `[pkg.name]` resolves absolutely. Further prefixes, `record:`, `trait:` and `type:`, are not
admitted until experience asks for them (§7.6), and a kind can be added without breaking a
reference. Completion after a prefix offers what this section resolves (§5).

Union branches: `[Union.Branch]` resolves when the union alias resolves and one of its branches has
the label `Branch` (`docs/specs/union-branches.md` §2). The target is **the branch**, where its own
`///` lives. The named branches of a union have distinct labels
(`docs/specs/union-branches.md` §2.2). So a label is as unique an address as a shape, and no branch
reference is ambiguous (§8, Q1).

A reference resolves against the resolved branch list of the union, which is flattened and merged
(`docs/specs/union-branches.md` §1). `DocTarget.Branch.index` is a position in that list. It is the
position in the alias's declaration only for a union that composes no other union. A consumer that
needs the declared site of a branch, such as its `///`, its written type or its document, looks the
branch up by its label instead (§5).

`[Union.[]]` / `[Union.[:]]` resolve the same way against the union's list / map branch (a
transparent alias to a container has already collapsed into one, so the shape is its only name);
a shape on any other owner, or on a union that has no branch of that shape, is unresolved, with the
did-you-mean pool naming the union's branches, its shapes among them, so `[U.[:]]` on a list-only
union offers `[]`. The shape is a unique address, since a union has at most one list branch and one
map branch (`docs/specs/union-branches.md` §2.1).

Outcomes, per reference site:

- **resolved**: one target, either a decl (`QName` + kind), a property (`owner QName`, name, and
  the declaring trait if trait-supplied), or a branch (`union QName` + branch type).
- **ambiguous**: several candidates, either a simple name that two imports declare or a block name
  that several declarations share. It renders as an unresolved reference does, and its warning
  names every candidate.
- **unresolved**: nothing matches, or the form is illegal (two member segments; a shape on an
  owner that has no such branch).

The kind of a resolved alias is what its right-hand side declares. `type U = A | B` is a union and
`type P = Int where it > 0` a refinement. Any other alias is a transparent alias, `type AP = Port`
and `type AU = U` included, which names the type it aliases and has no type of its own
(`DocDeclKind.TransparentAlias`). The code does not meet this today for an alias of a refinement or
of a union alias. The resolver reads `type AP = Port` as a refinement and `type AU = U` as a union,
since the registry stamps the alias's name on the refinement or the union that the alias resolves to
(`SchemaRegistry.typeAliases`). The `TODO` of `aliasKind` in `XdlsDocResolver.kt` marks the work,
and §5 states its effect on the facade.

An unresolved or ambiguous reference **renders as the author's literal text** in every surface
(the facade keeps escaping it, as today) and raises `W-DOC-UNRESOLVED-REFERENCE` /
`W-DOC-AMBIGUOUS-REFERENCE` (`xdl.eval.DiagnosticCodes`) at the reference's range. Both are
W-class, per the repo's dash-category code grammar, and never R-class (a docs mistake must not fail
a registry build, a plugin build, or a settings evaluation). The message names the reference and,
when the text is within Damerau-Levenshtein 2 of a resolvable name, offers it (`DidYouMean`
scope-aware, as for config properties).

The message shapes follow, one per outcome. The ambiguous one is R5's sentence verbatim, so an
author who has met `ambiguous reference 'X'; defined in …` on a `TypeRef` reads the same words here.

| outcome | message |
|---|---|
| unresolved | `unresolved doc reference 'X'` (+ `; did you mean 'Y'?` / `; did you mean one of 'Y', 'Z'?`) |
| unresolved, >1 member segment | `unresolved doc reference 'X'; a doc reference names at most one member after the declaration — name the property's type instead` |
| ambiguous, imports | `ambiguous doc reference 'X'; defined in 'a', 'b'` |
| ambiguous, extension or root block name | `ambiguous doc reference 'extension:r'; the block name is declared by 'a.A', 'b.B'` (likewise `'root:r'` for a shared block name) |

The did-you-mean pool is the set of names resolvable at that position: for a bare name, the
declarations in scope plus the enclosing declaration's members; for a dotted member, that
declaration's members; for a prefixed one, the declared names of that kind that resolve in scope,
and the block names that one declaration of that kind declares. The code does not meet this today
for a prefixed name, as §5 states for completion, which reads the same pool.
The >1-member-segment message is used only when a shorter prefix does name a declaration.
Otherwise the author's mistake is elsewhere, and the plain unresolved message is the honest one.

## 4. Where it lives (`:xdl-eval`, off the hot path)

The syntactic pass is pure text and lives in `:xdl-text`. The resolver is a separate class in `:xdl-eval`,
**`XdlsDocResolver`**, built over a frozen `SchemaRegistry` and consulted only by tooling and
codegen:

- `DocReferenceScanner.scan(text: String): List<DocReferenceSite>` (`:xdl-text`): every reference form
  of §2 with its range inside the doc text, plus its target and display halves and a range per path
  segment (code spans, fences, escaped brackets, inline links and images skipped, by the same span
  rules that `DocMarkdownEscaper` applies, shared as `DocMarkdownSpans` so they cannot drift).
  `matchAt(text, at, end, backslashes)` is the same grammar one position at a time, for a consumer
  already walking the text under those rules. That consumer is the escaper, which asks it what a
  `[` opens instead of scanning the text a second time.
- `resolve(site, scope: DocScope): DocResolution` (`:xdl-eval`): the resolution of §3, into
  `Resolved` / `Ambiguous` / `Unresolved`, where `DocScope` is (document package, imports,
  enclosing decl `QName`).
- `resolveDocument(documentName, file, sourceMap): List<ResolvedDocReference>` (`:xdl-eval`): the
  whole-file form, which scans and resolves each doc position the grammar has, with source-absolute
  ranges for the form and for each of its segments (`DocTextMap`). `resolveAt(…, cursor)` is the
  cursor-sized twin. It reads the run the cursor is in and nothing else, which is all a hover or a
  goto reads. `warningsFor(documentName, file, sourceMap)` is the resolve-then-warn form every
  reporting caller uses, over the shared `DocResolution.Problem` arm.
- `docPositions(file)` (`:xdl-eval`): the doc-position walk itself, published so the editor's
  completion probe selects the cursor's run from the same enumeration instead of mirroring it.
- `declsInScope` / `declFor` / `membersOf` / `prefixedCandidates` (`:xdl-eval`): what §3 could resolve
  at a reference position, for completion to dress. Published because the rule is the resolver's:
  a candidate it would refuse is an item that warns the moment the author accepts it.

`SchemaRegistry.build` does not call it, `Evaluator.evaluate` never sees it, and it holds no cache:
consumers resolve on demand (the LSP per hover/diagnostic pass over one document, codegen once per
generated file). The consumer supplies the scope, not the registry (§7): every consumer of
a doc reference already holds the `SchemaFile` the doc came from (the LSP its document pool, codegen
its source set), so a per-document `(package, imports)` table on the registry would be state added
for no reader, and the `typeAliases()` exception (data the build already had, with no other way to
observe it) does not apply. `DocScope` is therefore `(packageParts, imports, enclosing decl `QName`)`,
built by `DocScope.of(file, decl)`. The enclosing declaration's kind is deliberately not a field,
being a registry fact derived from the qname rather than a second source of truth an AST-walking
caller could get wrong. Neither is the enclosing property, because §3 resolves a bare member against
the enclosing decl either way, so the doc on `Decl` and the doc on `Decl`'s property see the same
members. `resolveDocument(documentName, file, sourceMap)` builds one scope per declaration while
walking a file, so the common case is one call; the source bytes it maps ranges back through come
off the `SourceMap` the parse already carries. A resolved decl already knows its
`documentName`/`loc`. The scanner's grammar is pure text and lives in `:xdl-text` beside
`LiteralScanners` (with `DocMarkdownSpans`, the span rules it shares with the escaper, and
`DocTextMap`, which maps a doc-text offset back to a source offset, since the text is not a
substring of its source); the resolver stays in `:xdl-eval` because only the registry knows merged
trait properties.

## 5. Tooling obligations

**Language server** (`:xdl-lsp` + `:xdl-lsp-core`), on `.xdls` documents:

- *Diagnostics*: §3's two warnings, published with the document's other schema diagnostics.
- *Rendering*: a hover and the documentation of a completion item show a `///` doc as Markdown,
  after `sanitizeDocMarkdown` in `:xdl-lsp-core` has neutralized the forms by which a doc could
  fetch a resource, run a script or inject HTML. Raw HTML, a blockquote and an autolink in prose
  then show as text, a link of a scheme that the sanitizer does not allow shows as its label, an
  image shows as its alt text, and a link reference definition shows as text. A code span and a
  closed fenced block stay as written. The doc comment of `sanitizeDocMarkdown` gives the rules,
  and why the server applies them and does not leave them to each client. The code does not meet
  the rules today in three cases, each a `TODO` of `sanitizeDocMarkdown`:
  - a link whose destination is kept is copied whole, so an image, raw HTML or a disallowed link in
    its label reaches the editor;
  - a scheme spelled with character references, such as `&#106;avascript:`, is kept;
  - a link reference definition inside a list item, or one whose label runs onto the next line, is
    kept, so a reference-style image can resolve to it and be fetched with no click.
- *Hover* on a reference: the target's own hover (its `///` docs, declaration line), as hovering
  the declaration's name would show (`DocReferences.hoverMarkdown` in `:xdl-lsp-core`). An
  unresolved or ambiguous reference hovers its diagnostic message, and the doc comment of that
  function says why. In the rendered `///` text of a hover, a resolved reference becomes a link
  that the editor can follow, `[Name](file:///…#L<line>:<character>)` (`DocLinks.linkify`). A
  shortcut reference with a kind prefix displays without it, and a two-part reference keeps the
  author's display. The fragment holds a 1-based line and a 0-based UTF-16 character, an LSP
  `Position` after the `L`, taken from the location that goto-definition returns. The code does not
  meet this today for a reference at the start of a line before a `:`, as in `[Foo]: the main
  root`. The sanitizer reads it as a link reference definition, and the hover shows it as text (the
  `TODO` of `sanitizeDocMarkdown`). `formatHover` writes the links, so every hover that renders
  `///` text through it links alike. The documentation of a completion item has no links, since the
  browser playground shares that surface and has no URI to link to.
- *Goto definition* on a reference: the target's declaration name. For a property, it is its name
  in the body that declares it, which is the trait's when a trait supplies it. For a branch, it is
  the branch's type expression in the alias that declares it (`DocReferences.targetLocation`). The
  branch is found by its label, not by its resolved position (`DocReferences.branchOf`). So for a
  union composed of other unions, it is the inner alias's own branch, in whatever document that
  alias is. The branch's `///` renders and links in that document's scope for the same reason. A
  label that no declared branch has yields no hover, no location and no completion item, and
  never a neighboring branch.
- *Find references* / *rename*: a resolved doc reference is a reference to its target. Renaming
  `FooRoot` rewrites `[FooRoot]` and the target half of `[text][FooRoot]`, never the
  display half; renaming a property rewrites `[Decl.prop]` and bare `[prop]` inside the decl.
- *Completion* in a reference being typed in a `///` comment, a shortcut reference or the target
  of a two-part one (`SchemaCompletionContext.DocReferencePosition`): the names that §3 would
  resolve at that position, from the candidate lookups of `XdlsDocResolver`, so that an accepted
  item raises no warning. After `[`, the members of the enclosing declaration, its properties or a
  union's branches, then the declarations in scope, members first. A branch item is labeled with
  the branch's label, a shape `[]` or `[:]` included. Its detail names the union, with the branch's
  type text where it differs from the label. After `[Decl.`, that declaration's members. After
  `[root:` or `[extension:`, the declared names of that kind that resolve in scope, and the block
  names that one declaration of that kind declares, the prefix being the only way to reach a block
  name. A shared block name is offered for none of its roots (§3). An item inserts its name as
  plain text. The scope of a `///` run is read from a clean parse of the document, so in a document
  that does not parse the position offers nothing (`Completions.computeForSchema`). The code does
  not meet this today in two cases:
  - a block name that several extensions declare is offered, as one item, and so is a declared name
    of that kind that two imports declare, though each resolves as ambiguous (the `TODO` of
    `XdlsDocResolver.prefixedCandidates`);
  - a shape typed whole, as in `[Size.[]` or `[Size.[:]`, is not read as a reference being typed,
    and the position offers nothing (the `TODO` in `docReference` of `SchemaCompletionContext.kt`).
- *Semantic tokens*: a resolved reference highlights as the name it spells, and not as comment
  text. One token covers the identifiers of its path, without a kind prefix or a shape, and the
  token of a two-part reference covers its target and not its display, which is the author's prose
  (`emitDocReference` in `SemanticTokensXdls.kt`). So a display that spans two `///` lines leaves
  the token whole, on the target's line. The type of the token is that of the target:
  - `property` for a property;
  - `class` for a root, a record, an extension or a trait;
  - `type` for an alias, whose declared name is `class`;
  - for a branch, `class` when the branch is a record and `type` otherwise.

  The token carries the `documentation` modifier. The base pass gives each `///` line a comment
  token, which splits around the reference (`mergeAndSort` in `SemanticTokens.kt`, which says why
  the comment token is not sent whole under it). An unresolved or ambiguous reference gets no token,
  and the comment token covers it. Like every token of a name, the token of a reference requires a
  clean parse of the document.

The language server resolves the references of the schemas of a context once, when it builds the
universe of the context, and publishes their warnings with the other warnings of the registry
(`Universe.docWarnings` in `:xdl-lsp`). A universe whose registry fails to build has none, since
every reference would be unresolved. Hover, goto, completion and semantic tokens resolve against
the text of the open document at each request.

LSP4IJ reads the fragment of a hover link and puts the caret on the target's name
(`LSPIJUtils.toPosition`). VS Code reads only the line, and opens it at its start, since it reads
a column only after a `,` (`extractSelection` in microsoft/vscode's
`src/vs/platform/opener/common/opener.ts`). For such a client, a declaration's keyword and a
property line's indentation are hover positions for what the line declares
(`SchemaNamedElement.hoverOnly`). They are hover positions only, never the origin of a rename or of
find-references, since no identifier is under the caret. The indentation reaches only the first
property name on its line (declarations are whitespace-separated, so a line may carry several), and
the gaps between properties on one line hover nothing. A client that lands at the start of such a
line shows the first property.

A branch hover is one reading at two positions. `[U.Branch]` renders `**<branch type>** (branch of
<alias>)` plus the branch's own `///` through `SchemaDecls.formatBranchHover`. The alias's
right-hand side, the only place where a branch's `///` is written, hovers through the same function,
and a `TypeRef` branch appends the referenced declaration's own hover one section below. Writing the
branch line twice would let the reference and the declaration disagree about the same branch.

Find-references and rename act on the segment that spells the name, and never on the whole form.
One rule maps a segment of a resolved reference to the declaration or the property that it names
(`DocReferenceRefs.spelledBy` in `:xdl-lsp`). The cursor and the walk of the occurrences both read
it, so a position that a rename starts from is a position that it rewrites. At the cursor,
`[Decl.prop]` starts a rename of the declaration from one segment and of the property from the
other. These spell no name: a package qualifier, a kind prefix, a primitive or structural union
branch, an unresolved reference, and the display half of `[text][Name]`, which is the author's
prose. Renaming `U` still rewrites the `U` of `[U.[]]`.

A rename keeps to the name it renames. Renaming a block name rewrites `[root:javaLib]` and leaves
`[root:JavaLibrary]` alone. A prefixed reference that resolved to a declaration it does not spell
by name spells the block name, since §3 tries the declared name first, so the two cases need no
lookup in the registry. Each schema of the fan-out is resolved against the registry of its own home
universe, as the walk of its type references reads its own index. A reference in a library schema
then shows in find-references, and when that schema is read-only it refuses the rename whole, as
any other occurrence there does.

**Codegen** (`xdl-plugins`, in the doc comment of the generated Java, §10): the generator
translates a resolved reference into JEP 467's two-part form, `[display][target]`. The display is
the author's text, and the target is the Java element (`DocReferences`). So the `_` that
`JavaNames.javaName` adds to a name such as `package` stays out of the prose: `[package]` reads
"package" and links to `package_`. In the table, `X_` stands for the Java name of `X`, which
differs from `X` only for a name that `JavaNames.javaName` escapes.

| reference in the schema | emitted in the generated Java | notes |
|---|---|---|
| `[Decl]` | `[Decl][Decl_]` | `Decl` is a root, a record, an extension, a trait, a union or a refinement. A target in another package than the file's is qualified, `[Decl][a.b.Decl_]`, and the link adds no `import` (`generatedTypeOf` in `DocReferences.kt`). |
| `[prop]` inside `Decl`, and `[Decl.prop]` in the file of `Decl` | `[prop][#prop_()]`, `[Decl.prop][#prop_()]` | javadoc's form for a member of the type it documents |
| `[Decl.prop]` in another file | `[Decl.prop][Decl_#prop_()]` | A property that a trait supplies links through the facade of `Decl`, and javadoc resolves it by inheritance. |
| `[Union.Int]`, a primitive branch | `[Union.Int][Union_.IntValue]` | the branch's wrapper record, a record nested in the union, which holds the branch's doc comment (§10.1) |
| `[Union.[]]`, `[Union.[:]]` | `[Union.[]][Union_.ListValue]`, `[Union.[:]][Union_.MapValue]` | the wrapper records of the list branch and of the map branch. The display keeps the shape, since link text admits balanced brackets (§2). |
| `[Union.Rec]`, a branch that the union permits | `[Union.Rec][Rec_]` | the generated type of the branch: a record's facade interface, a refinement's Java `record`, or the `enum` of a `Symbol` set refinement |
| `[Union.Rec]`, a foreign branch | `[Union.Rec][Union_.RecValue]` | the branch's wrapper record, named after the branch's label |
| `[root:Name]`, `[extension:Name]` | `[Name][Decl_]` | The display drops the kind prefix, so `[extension:hotReload]` becomes `[hotReload][HotReload_]`. A block name displays as written and links to its declaration. |
| `[text][Name]` | `[text][<target>]` | The display is the author's text. |
| `[defaults]`, a quotation slot | `_defaults (schema only)_` | in italics, with no link and no warning (below) |
| `[Alias]`, a transparent alias | `\[Alias]` | It resolves, and has no Java element to link to. So does a declaration in a package that Java cannot spell. |
| an unresolved or ambiguous reference | the text, escaped | with a warning (below) |

A branch that the union permits has no Java element of its own. Java has no element for `Rec` as
a branch of `Union` other than `Rec`, which is a subtype of the union. So the link names the
generated type, and javadoc shows that type's doc comment and not the branch's. It is the only
lossy mapping of the table (§7.2). The target is the declaration that generates the type, and not
the name under which the branch resolved; see `named` in `DocReferences.kt`. A foreign branch is
one that the union cannot permit, since the generation does not emit its type in the union's
package. Its wrapper record is its Java element, so its link is exact. The generator and the link
read one decision of which branches are foreign (`NamedBranchCarrier` in `JavaGenerator.kt`), so a
link names only a wrapper record that the generator writes.

A quotation slot is a property typed `[default]` or `[String: default]`
(`docs/specs/defaults-as-typed-data.md` §3.2). It resolves in the schema, and the facade has no
accessor for it. A link to a missing member is a doclint error, which would make a mistake in a doc
fail the build (§3). So the generator writes the display in italics, followed by `(schema only)`
inside them, with no link and no warning. The italics set the name apart from the prose. The suffix
says why the name has no link, since italics alone say "a name, not a link" only to a reader who
knows the rule. The escaped text of a transparent alias was the alternative. It reads as prose,
while the name is live in the schema, where the editor links it. The rule is for a quotation slot
only, and a transparent alias and a declaration in a package that Java cannot spell keep the
escaped text. The code does not meet this today for a slot typed by a transparent alias, such as
`type Rules = [default]`, which gets an accessor; see the `TODO` of `isDefaultsSlot` in
`JavaGenerator.kt`.

An alias of a refinement or of a union alias, such as `type AP = Port`, is a transparent alias,
and no type is generated for it. The resolver reads it today as a refinement or a union (§3), and
the generator then links `[AP]` to a type that it does not generate, as `[AP][AP]`. Doclint
reports `reference not found`, an error. The `TODO` of `aliasKind` in `XdlsDocResolver.kt` marks
the work, and the `TODO` in `DocReferences.translationOf` its effect here.

The display is copied as the author wrote it, and is not escaped. The generator emits a
translated form whole, so the `@` rules of §10.2 do not run inside its display. A javadoc tag in a
display, a short piece of the author's prose, does not justify a second escape inside the form, and
an author can write the tag outside the brackets.

Codegen reports a reference that resolves to nothing or to several declarations as a warning, in
§3's words, which the editor shows too, and does not fail. The warnings are
`CodegenOutput.warnings`, which `XdlCodegenTask` logs at WARN. The escaper escapes every reference
form that the generator does not translate (§10.2).

Each target form that the table emits resolves under JDK 25's `javadoc -Xdoclint:all`, and renders
with the author's display: `Foo`, `a.b.Foo`, `#bar()`, `Foo#bar()` for a member inherited from a
trait's interface too, `Outer.IntValue` and `a.b.Outer.IntValue`. A name that javadoc cannot
resolve is a `reference not found` error. That is why the generator translates only a reference
that resolves. An escaped `\[Foo]` raises no error.

**Playground** (`DocMarkdown`): renders a reference as its display text, as now; a clickable
rendering is the playground's concern and not required by this spec.

**Skills**: `xdl-authoring`'s doc-comment reference (the `[FooRoot]` gallery line becomes a
real example, with the two-part form and a property reference beside it) and
`xdl-gradle-plugin-authoring`'s §3 (what the facade emits, the table above); `evals.json` gains a
reference case. `xdl-skills` keeps the gallery honest.

## 6. Configuration-side docs (deferred)

`///` docs in `.xdl` (preset docs, presets-spec §13) use the same markdown and will use the same
reference syntax against the configuration's schema universe, as in a preset doc naming the root it
refines, `[javaLib]`, or a property, `[JavaLibrary.javaVersion]`. Scope rules for a config document
(no `package`/`import`; the registry's whole namespace, root block names included) are a separate
slice; until then the escaper-equivalent rendering (literal text) holds there, and no diagnostic is
raised for config-side references.

## 7. Decisions

1. **Member syntax is dotted**, `[Decl.prop]`, with a bare `[prop]` resolving from inside the
   declaring scope. (Javadoc's `#` is javadoc's; xdls names are dotted qnames, KDoc uses `.`.)
2. **Scope mirrors the language**, the own package first, then the imports, with a name that two
   imports declare ambiguous, and **union branches are addressable** as `[Union.Branch]`, the link
   pointing at the branch. That the Java target of a permitted record or refinement branch is the
   branch's generated type, and not the branch, is accepted (§5).
3. **Unresolved = literal text + W-class diagnostic**, never a build failure.
4. **Resolution lives in `:xdl-eval`** as a separate class (`XdlsDocResolver`) over `SchemaRegistry`,
   never on the build or evaluation hot path.
5. **An author links a URL with a CommonMark inline link**, `[Label](URL)`, which is not a
   reference (§2). The generator copies it as written (§10.2).
6. **Block names need an explicit kind prefix**, as in `[extension:hotReload]` and `[root:javaLib]`,
   since a block name could belong to either namespace. A bare name never resolves to a block name.
   The prefixes are these two only. The declared names of every kind share one namespace in a
   package (`docs/specs/schema-registry.md` §4.1), so a `record:`, `trait:` or `type:` prefix would
   only assert a kind or override the shadowing of a member, which `[pkg.name]` already does. The
   set is to be revisited after experience. The declared name is accepted under a prefix, and the
   prefix is dropped from every rendering.
7. **Hover links are file links**, `file://…#L<line>:<character>`, to the target's name in its
   document (§5). LSP4IJ parses this form, and ignores a fragment with no `L` or with a `,`
   separator. VS Code reads only the line, so a declaration's keyword and a property line's
   indentation are hover positions for what the line declares (§5).
8. **A branch is addressed by its label**, which is unique within its union
   (`docs/specs/union-branches.md` §2.2). The decision it replaced is §8, Q1. The W-class
   ambiguity stays for a simple name that two imports declare.
9. **A reference to a `[default]` or `[String: default]` quotation slot renders as
   `_display name (schema only)_` in the generated Java**, in italics, with no link and no warning
   (§5, §8 Q2). The editor treats it as the property reference it is. The name resolves in the
   schema, so hover, goto, find-references and rename act on it, and the hover's Markdown links it.
   The facade has no accessor to link to, and the schema has a declaration. The rule does not
   extend to a transparent alias, whose reference stays escaped text.
10. **The consumer supplies the scope of a resolution** (§4). Whoever holds the referencing
    `SchemaFile` builds the `DocScope` from it: the language server from its document pool, codegen
    from its source set. The registry keeps no table of the package and the imports of a document.
    The exception of `typeAliases()` does not carry over. That method keeps data that nothing else
    shows, while the package and the imports of a file are the most visible thing in it. The kind of
    the enclosing declaration is a fact of the registry, derived from the qname, and no field of
    `DocScope`. Neither is the enclosing property, which the resolution of §3 never reads.

11. **A union's structural branches are addressable by shape**: `[U.[]]` names the list branch
    and `[U.[:]]` the map branch, spelled as the language spells an empty list and an empty map.
    They were the only branches that a doc could not name. Two facts make the shape an address.
    `:xdl-eval` caps a union at one list branch and one map branch after flattening, so a shape is a
    unique address by a rule of the language and not by convention (`docs/specs/union-branches.md`
    §2.1). And the generator emits the wrapper records `U.ListValue` and `U.MapValue` for them, so
    the generated Java has an element to link to. CommonMark makes the forms work. A shortcut
    `[U.[]]` is not a link, since a link label admits no unescaped bracket, so it renders as
    written, as an unresolved reference does. The forms that the editor and the generator emit,
    `[U.[]](file://…)` and `[U.[]][U_.ListValue]`, are links, since link text admits balanced
    brackets. The kind prefix and the shape compose freely in the grammar: `[root:U.[]]` scans and
    fails at resolution, since a root has no branches. The scanner then stays a pure grammar, and
    the author gets a diagnostic and not silent prose.

## 8. Questions

- **Q1, branches of one simple name from two packages** (`a.Foo | b.Foo`). The question was whether
  to leave `[U.Foo]` unresolvable, or to admit a package-qualified branch segment, `[U.a.Foo]`. It
  was first ruled as implemented. `[U.Foo]` raised `W-DOC-AMBIGUOUS-REFERENCE`, naming both
  packages, rather than failing silently. The distinct-label rule closed the question
  (`docs/specs/union-branches.md` §2.2). The named branches of a union have distinct labels, so the
  registry build rejects `a.Foo | b.Foo` at the later branch, and no doc reference meets the clash.
  A simple name is then a unique branch address, and `[U.a.Foo]` has nothing to add. The ambiguous
  arm of `XdlsDocResolver.branchIn` is unreachable in a built registry.
- **Q2, a reference to a `[default]` or `[String: default]` property**, the slot of a defaults or
  presets host. The question was what the generated Java writes for it, since the slot generates no
  accessor and a link to a missing member is a doclint error. The answer is the italic display of
  §5, followed by `(schema only)`, in the generated Java only and with no warning. The editor keeps
  every surface that it has for a property reference. The reference resolves in the schema, since
  the resolver does not read the quotation type, and the owner's merged property list holds the
  slot as any other property. So hover shows the property's hover, the rendered `///` links it
  (`[display](file://…#L<line>:<character>)`), goto navigates to it, find-references and rename
  treat it as a property reference, and semantic tokens upgrade it.

## 9. The inline link destination the walk reads

`DocMarkdownSpans` in `:xdl-text` reads an inline link, `[Label](destination)`, as one opaque region
(§4): the escaper copies it through, and the scanner finds no reference in it. Where the destination
closes is decided by `destinationEnd` in `DocMarkdownSpans.kt`, by a reading of CommonMark 0.31.2
§6.3 that is wider in what it admits before the closing `)`.

What the walk reads as a destination:

- the angle-bracket form, `<…>`, up to its `>`, with no unescaped newline and no unescaped `>`;
- the bare form, up to the `)` that balances the opening one, with no unescaped newline.

A backslash escapes the character after it in both forms. An unescaped newline is refused in both,
where §6.3 admits one line ending between the components of a link, and a title spanning lines; the
reason is in the doc comment of `destinationEnd`.

What the walk admits before the closing `)` that §6.3 refuses:

- in a bare destination, a space and every ASCII control character: the bare form runs to the
  balancing `)` whatever stands before it;
- after an angle-bracket destination's `>`, anything up to the balancing `)`, where §6.3 admits
  only spaces, tabs, one line ending and a title;
- an escaped line break, `[a](u\⏎v)` or `[a](<u\⏎v>)`, since the backslash skip runs before the
  newline test. §2.4 escapes ASCII punctuation only, so to §6.3 the backslash is literal and the
  line ending ends the destination;
- an unescaped `<` inside an angle-bracket destination, `[a](<u<v>)`. The code does not meet §6.3
  here today; the `TODO` in `destinationEnd` marks it.

The first two are what lets the walk read a link title, `[a](u "title")` or `[a](<u> "title")`,
without the title grammar of §6.3: the quoted or parenthesized title is read as part of the
destination, and the form is a link, which is what §6.3 makes of it too.

Refusing the space alone would be wrong. Without the title grammar, `[a](u "title")` would not
close and the form would be prose; the escaper would then escape or translate its `[a]`, and the
author's link would be lost either way. Refusing it correctly needs the title grammar, which the
walk does not have; the `TODO` in `destinationEnd` marks that work.

The consequence is what the admission gets wrong: a bare destination followed by more than a title,
of which `[a](u v)` is the plain case, and the other admissions above alike. Each is a link to
the walk and prose to CommonMark. The escaper copies it through unchanged, javadoc reads its `[a]`
as a shortcut reference to a Java element named `a`, and doclint reports `reference not found`, an
error (§5).

## 10. The doc comment of the generated Java

`xdl-plugins` writes the `///` doc comment of a schema item into the doc comment of the Java
element that the item generates. Two passes make the text: the escape of the Markdown, which
translates each reference as it goes (§10.2 and §5), then the Java lexical pass (§10.3).
`formatDocComment` in `JavaGenerator.kt` runs them in this order. The charset of the generated
files is §10.4.

### 10.1 The form

The generator writes a JEP 467 Markdown doc comment: one `///` line for each line of the text, and
a bare `///` for an empty line. An XDL doc comment is Markdown (`README.md`, "Documentation"), and
so is a JEP 467 doc comment, so the text keeps the author's lines, code spans and paragraphs. javac
reads a `///` line as a line comment at every release, so the generated Java compiles on the JDK 17
toolchain. The javadoc of JDK 23 and later renders it.

A `/** … */` doc comment was the alternative, and it loses for two reasons. Javadoc reads its body
as HTML, so the generator would have to translate the author's Markdown. And a `*/` in the text, as
in the glob `src/**/*.kt`, would end the comment, while a `///` comment ends with its line.

The doc comment of each kind of schema item goes on a Java element:

- a root, a record, an extension or a trait: its facade interface;
- a union: its `sealed interface`;
- a refinement: its `record`, or the `enum` of a `Symbol` set refinement;
- a property: its accessor, on the facade of the declaration or of the trait that declares it. A
  quotation slot has no accessor (§5), so the generator does not write its doc comment;
- a union branch: its wrapper record, a record nested in the union, for a primitive, a list, a map
  or a foreign branch. A branch that the union permits is a type of its own, with the doc comment
  of its declaration, so the generator does not write the doc comment of the branch. The editor
  shows it on the branch (§5).

A type or a member whose Java name differs from its schema name ends its doc comment with a note
that gives the schema name (`docs/specs/generated-java-names.md` §2.3).

### 10.2 The escape

The generator copies the text as the author wrote it, and escapes, in prose, only the forms that
javadoc reads as a reference to a Java element or as a javadoc tag, where CommonMark reads text.
JEP 467 reads a doc comment as CommonMark with additions, and an XDL doc comment is CommonMark with
no subset (`README.md`, "Documentation"). An escape of anything else would change the Markdown that
the author wrote, such as a heading, an entity or raw HTML. The alternative was to escape every form
outside the subset that the playground renders (`DocMarkdown` in `:playground-app`). It loses,
since an XDL doc comment has no subset, and what the playground renders is the playground's
concern. `DocMarkdownEscaper` escapes three forms:

| written | emitted | reason |
|---|---|---|
| `[Foo]`, `[text][Foo]`, and any other `[` of prose | `\[Foo]`, `\[text]\[Foo]` | With no link definition, CommonMark reads a reference form as text. Javadoc reads it as a link to a Java element, and doclint reports `reference not found`, an error, when there is none. |
| `{@code x}` | `{&#64;code x}` | A `{@` opens an inline javadoc tag. |
| `@param x`, first on its line | `&#64;param x` | A `@` before any other character of its line, whitespace aside, opens a block tag. |

JEP 467 also adds tables, as GitHub Flavored Markdown writes them. The escaper copies a table, and
the javadoc of JDK 25 renders it as a table.

The escaper translates a reference that resolves, and does not escape it (§5). It escapes every
other reference form, such as the list type `[T]` in prose, and every other `[` of prose. So an
unresolved or ambiguous reference, a transparent alias, a declaration in a package that Java cannot
spell and an image of the reference form, `![alt][Foo]`, all stay text. The escaper copies a `]`,
which opens no link, and a `[` that the author escaped. The `@` rules write a numeric character
reference, which opens no javadoc tag and which CommonMark decodes to the `@` that the author wrote
(`AT` in `DocMarkdownEscaper.kt`). A backslash before a `{@` or a `@` is the case of `appendOther`
in the same file. The escaper copies the rest of the text: `\`, `<`, `&`, `#`, `>`, emphasis,
lists, headings, raw HTML and entities.

The escape is for prose only. The escaper copies a code span and a fenced block, since an escape
there would show as written, and javadoc reads no tag and no reference there (checked on JDK 25).
The span rules are those of `DocMarkdownSpans` in `:xdl-text`, under which `DocReferenceScanner` finds
a reference too. So "not escaped here" and "not a reference there" are one fact (§4).

The escaper copies an inline link, `[Label](URL)` or `[Label](<URL>)`, and an image,
`![alt](src)`, whole. CommonMark and javadoc read their syntax alike, and with them an author links
a URL (§2). Of the link syntax, only the reference forms are javadoc's addition. Where a link ends
is `DocMarkdownSpans`' reading of its label and its destination (§9). An autolink,
`<https://…>`, takes no rule, since nothing escapes a `<`.

The translation of a reference is part of the escape. At each `[` of prose, the escaper asks
`DocReferenceScanner.matchAt` which form opens there, and asks `DocReferences` for the translation
of that form, which then replaces the form. A translation holds brackets that the `[` rule would
escape, so the escaper makes it during its walk, and no second scan of the text reads it (§4).

**Open question: a tag or a reference form inside an inline link.** The escaper copies an inline
link or image whole, so a `{@` anywhere in it, and a reference form or a first `@` of a line in its
label, reach javadoc unescaped. Javadoc reads each as a tag or a reference, against the rule above:

- `[x](https://e/{@code y}/z)` corrupts the URL;
- `[see [Nope] here](url)` is a doclint `reference not found` error, and breaks the outer link;
- a label that runs onto a line that starts with `@param` gives the doclint error
  `@param name not found`.

Escaping a nested `[` would break the outer link in CommonMark, so the fix is not the `[` rule
applied inside a link. Whether the escaper escapes anything inside a link, and how, is open for the
team.

**The editor.** The language server does not render every form that javadoc renders. It sanitizes
a doc before it shows it (§5). The generated Java keeps the forms that the sanitizer changes as the
author wrote them.

### 10.3 The Java lexical pass

A doc comment is Java source. Before javac reads a token, a comment included, it translates the
Unicode escapes of the file (JLS 3.3) and divides the file into lines (JLS 3.4).
`neutralizeLexicalHazards` in `JavaGenerator.kt` rewrites the text after the escape, so that
neither translation reaches inside a `///` comment:

- It drops every carriage return (CR). A lone CR ends a line (JLS 3.4), so a CR in a doc line ends
  the comment, and javac reads the rest of the line as code. For example, the doc text
  `A CR here<CR> int injected();` would add a method to the interface. A schema checked out with
  Windows line ends brings a CR into each doc line, since the schema lexer cuts a doc line at `\n`
  only (`LiteralScanners` in `:xdl-text`).
- It rewrites each eligible `\u` as `\u005cu`. A `\u` is eligible when an even number of
  backslashes come right before its backslash (JLS 3.3). javac translates an escape first, so
  `\usr/local` is the error `illegal unicode escape`, `\u000A` ends the line, and `\u00e9` changes
  the author's text. From `\u005c`, javac makes a backslash that cannot start another escape, and
  then reads the author's six characters as written.

| in the schema | in the generated Java |
|---|---|
| `/// Home lives under \usr/local` | `/// Home lives under \u005cusr/local` |
| ``/// Matches `\u000A` here`` | ``/// Matches `\u005cu000A` here`` |
| ``/// A code span holding `\\usr` `` | unchanged |

The pass runs after the escape, since it guards the text that javac reads, whatever the escape
wrote. It is a pass over Java source, not over Markdown, so it rewrites prose, code spans and
fenced blocks alike.

The rewrite does not double the backslash into `\\u`, which javac would not translate either.
CommonMark reads `\\` as one backslash in prose and as two in a code span, so the doc would render
two ways. After javac's translation, `\u005cu` is the author's `\u` in both.

### 10.4 The charset

The generator writes every file in UTF-8 (`GENERATED_CHARSET` in `XdlCodegenTask.kt`), and a doc
comment carries the author's characters, those outside ASCII included, such as `—`. A Java project
compiles the generated Java with the rest of its `main` source set, and documents it with
`javadoc`. Each task reads it in its `options.encoding`, which, when the build sets none, is the
default charset of the JDK, the platform's on JDK 17. So in a Java project, `XdlGradlePlugin` sets
the `options.encoding` of `compileJava` and of `javadoc` to UTF-8 when the build sets none, and a
build that sets its own keeps it. The doc comment of `XdlGradlePlugin` states this for a plugin
author, and `wireJavaProject` in `XdlGradlePlugin.kt` gives the reason for each task.

## 11. Related documents

- `docs/specs/xdl-doc-comments.md` — the lexical/attachment rules for `///` docs.
- `docs/specs/presets-spec.md` §13 — preset documentation semantics (§6's future consumer).
- `docs/specs/generated-java-names.md`: the Java names of the generated code, among them the
  escape that the target of a translated reference takes (§5).
- `libs/conventions` (`JavaNames`) — the one xdl→Java identifier escape the target half applies.
