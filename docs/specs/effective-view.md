# The effective view of a configuration (spec)

Status: implemented, with the deviations that §3.4 and §5 state, a range that §8.1 states the
projection does not give yet, and the deviations of §8.2.

This document specifies the effective view: the effective definition of a configuration, rendered as
a `.xdl` document with a sidecar that holds its provenance, and the way the language server serves
the pair. It also states, in §8, the ranges that the nodes of the effective tree carry, and the rule
a walker follows to map a node of the tree to a range in its document. Its readers are the
maintainers of the renderer, `EffectiveViewRenderer` in `:xdl-eval` (§3), of the sidecar and the editor
surfaces in `:xdl-lsp` (§2, §4 and §5), and of any tool that reads the effective tree (§8). The
nodes of the tree and the choice between them are in `docs/specs/composable-defaults-spec.md` §8.

## 1. What it is

The command `xdl.showEffectiveDefinition` of the language server renders the cached effective
definition of a configuration as a pair of files. One is a `.xdl` document that parses. The other is
a JSON sidecar that holds what the text leaves out: the provenance of each span, the detail of a
composition, the removed elements, the clips of a window and the poisons. The language server
recognizes the rendered file as an effective view, a class of derived document beside the copies of
the defaults of a binary plugin (§5). It serves the surfaces of a view from the sidecar, and never
evaluates the view.

Two properties motivate the shape:

- Copy and paste as a migration. The provenance is in inlay hints and not in comments, so the text
  is clean and valid XDL. An author can flatten a composed configuration into one explicit file. A
  variant with the provenance in comments could be rendered from the same sidecar (§6).
- Navigation to an origin. The spans of the sidecar carry the origin of each value, a document and a
  range. Goto-definition on a value then navigates to the rule, or to the line of the configuration,
  that set it.

## 2. The artifact

- Location. The pair is written under `<build root>/.gradle/xdl/lsp/effective/`, in the scratch
  area of the language server. The build root is found as for the other files of that area, the
  text of `xdl.explainValue` and the copies of the defaults of a binary plugin
  (`Coordinator.scratchRootFor`). No selector of a manifest matches a file there, so no context
  claims a view.
- Names. The view of `app.gradle.xdl` is `app.effective.xdl`, and its sidecar
  `app.effective.json`. The name does not match the `*.gradle.xdl` glob of the build scripts. The
  configurations of two directories can have one basename. When the sidecar at the plain name
  records another source, or cannot be read, the view takes a suffix: a `-` and the first 8 hex
  digits of the SHA-256 of its source URI (`EffectiveViewFiles.namesFor`).
- Stamps. The sidecar records the URI of its source, the version of the source document whose tree
  the view renders, and the SHA-256 of the rendered text (§4). A reader that finds a text whose hash
  differs treats the sidecar as absent. The plain surfaces of the view still work, and those of the
  provenance show nothing, with no error.
- Order. The sidecar is written first, and the text last. A reader between the two writes finds a
  hash that does not match the text, and reads the view as one with no sidecar, the safe reading.
  Who writes the text is in §2.1.
- Freshness. A view is written again only on command. When the cached tree of its source is of
  another version than the view's, the lens of an open view turns stale (§5). Each file is written only when its content changes, as every
  file of the scratch area is (`ScratchArea.writeIfChanged`).

### 2.1 Delivery

The command writes the sidecar itself, since only the server reads it. The text of the view is
written by the client when the client can, and by the server otherwise
(`Coordinator.deliverEffectiveView`):

- A client that applies a `create` resource operation, by its
  `workspace.workspaceEdit.documentChanges` and `resourceOperations` capabilities, gets a
  `workspace/applyEdit` request. Its edit is a `CreateFile` that overwrites, followed by a
  `TextDocumentEdit` that replaces the whole document with the text
  (`Coordinator.effectiveViewCreateEdit`). A client that omits the capabilities counts as one that
  does not apply the operation.
- The server writes the text for any other client. It also writes it when the client does not apply
  the edit, or when the request fails.

Either way, the server then has the client open the text with `window/showDocument`. It does not
open the sidecar, which is data. The delivery is a best effort. When it fails, for want of a build
root or by an error of the file system, the result of the command still holds the text.

The client writes the text when it can, rather than the server. IntelliJ shows at once a file that
it writes itself, and a file that another process writes only after a refresh of its directory. The
surfaces of an open view read its buffer, which takes precedence over its file
(`Coordinator.effectiveViewSession`).

## 3. Rendering rules (the `:xdl-eval` renderer)

`EffectiveViewRenderer.render(definition, head)` writes an `EffectiveDefinition` in the syntax of a
configuration. It records each fact of provenance in a `ProvenanceSpan` (§4) at its offsets in that
text, and returns the text and the spans as a `RenderedEffectiveView`. The offsets of a span are
offsets into the rendered text, never into a source document. A payload with a location in a source
document carries that location in its own fields, as a `CompositionOrigin` does. The dump of the
same tree, `EffectiveDefinitionDumper`, is not `.xdl`, and writes the provenance on its lines. A
literal is written by `renderPrimitiveLiteral`, as every module writes one.

### 3.1 The head

The view opens with the spelling of the root's block name that resolves at the top level of a
configuration (`docs/specs/root-block-names.md` §2.1). It is the bare block name, unless several
roots declare it, a shared block name (`docs/specs/root-block-names.md` §1.2). A bare head then
selects none of them, and the view opens with the root's qualified block name, such as `a.app { … }`
(`docs/specs/root-block-names.md` §1.3). Which spelling resolves is a question
for the registry, and the tree holds no registry. So the caller passes the head, which defaults to
the bare block name. Every span shifts by the length the head adds.

A root can have neither spelling. Its block name is shared, and it is declared in no package, or in
the package of another root that declares the same block name. A configuration reaches such a root
only by invoking a preset whose head names it, and its view keeps the bare block name. That view is
the only one whose head does not resolve, and the only exception to the round trip of §3.7.

### 3.2 What the text holds

- Every property is written, whatever its provenance: the configuration, a rule or a schema default.
  An effective view is for that. An optional property with no value is left out.
- The properties of a record are written in the order of the dump. That is the order of the schema
  declaration, except in the record value of a map key that a fold projects, deep-merged or from
  one `seed`. There, the properties are in the order in which the mentions of the key first name
  them (`foldRecordValue` in `ContainerFold.kt`, `plainRecordValue` in `ContainerProjection.kt`).
- An activated extension is written after the properties of its body, as its block name and its
  block, the syntax that activates it. Its block name carries an `extension` span (§4). The span
  holds the configuration's activation site (§3.5), and every rule that activated the extension.
  Activation is a union of mentions, so several rules can be listed and none of them wins
  (`docs/specs/composable-defaults-spec.md` §7). The evaluator gathers them from every rule path
  that reaches the instance (`docs/specs/composable-defaults-spec.md` §7.2), into
  `EffectiveExtension.activationOrigins`, which the dump does not show.
- A composed list or map is written as the plain literal of its result, with its elements in fold
  order, and never as an op record. The ops belong to the sources, and the view is the result. The
  provenance of each element is in its span. An element that a `remove` dropped is not written, and
  the `removed` span of the container records it.
- A record at a position whose declared type is a union is written with its typed head, such as
  `Corretto { … }`. This is more explicit than an original that structural inference resolved. A
  record at any other position is written as a bare block, since a typed head there is an error
  unless it invokes a preset.
- The branch that a union-typed value resolved to is written only for a record, as its typed head.
  The configuration language has no syntax for the branch of a scalar or of a container. The span of
  a union-typed property carries the branch, whatever its kind (`ProvenanceSpan.Property.branch`).
  No span of an element or of an entry of a union-typed container carries it.
- A quotation slot, a `[default]` list or a `[String: default]` map, is written as its rules, since
  a rule is a value (`docs/specs/defaults-as-typed-data.md` §3.2). Each rule is written as its `///`
  doc, its head as written and the block of its properties. A preset is preceded by its key and a
  `:`, and a key written as a bare identifier is written as a string. The extensions that the body
  of a rule activates are not written, since an `EffectiveDefaultsEntry` does not carry them. So the
  view of a rule that activates an extension does not show the activation.
- A poisoned value is left out, as §3.6 states.

### 3.3 Layout

The view is laid out with the indentation and the line width of the canonical format, two spaces and
100 columns (`docs/specs/canonical-format.md` §1.4). The renderer holds a copy of each value, since
`:xdl-eval` does not depend on `:xdl-format`. Every line break is written whatever the width, except in a
plain container:

- A plain list or map is flat when its one-line literal fits in the width (`configSourceLiteral`).
  Otherwise it is broken, one element per line, with a `,` after each. A plain container that holds
  a record has no one-line literal, and is always broken. A plain container has no span for each
  element, so its flat form costs a reader of the provenance nothing. The view then stays close to
  what an author writes by hand, for the copy-paste of §1.
- A composed list or map with elements is always broken, one element per line, with a `,` after
  each, whatever the width. It is the only shape with a span for each element. An inlay sits right
  after its anchor, and reads as well in either form. A reader that shows the provenance of each
  line in a column beside the text would put the spans of all the elements of a flat container in
  one row. Neither gate of §3.7 objects. The round trip ignores whitespace, and the trailing `,`
  keeps the broken form at any width (`docs/specs/canonical-format.md` §4.1).
- An empty list is written `[]`, an empty map `[:]`, and a record with nothing to write `{}`.

### 3.4 The provenance of a property

The span of a property carries the property's provenance, with one reframing. A record that a rule
contributes to a composed value is an element of a composed list, or the value of an entry of a
composed map, at any depth below it. It was evaluated in the body of the rule. The properties
written in the body have `Provenance.Config` in the tree, relative to that body, and the tree and
the dump keep it. The view gives each of them the provenance of the contribution instead, a
`Provenance.UserDefault` built from the scope, the document, the range and the layer of its origin.
A contribution with no scope, which only a synthesized origin is, gives `Provenance.Composed`.

The origin that frames a property is that of the nearest enclosing element or entry of a composed
value. It holds through records and plain containers, and each element of a nested composed value is
framed by its own origin. Every other provenance is kept as it is:

- a schema default holds wherever the record is;
- a user default or a preset names its rule already, as a leaf of a deep-merged `[K: Record]` value
  does (`docs/specs/composable-defaults-spec.md` §6.4 and §7);
- `Provenance.Composed` is that of a nested composed property;
- a `Provenance.Config` outside every contribution of a rule is the configuration's.

`ambientProvenance` in `EffectiveViewRenderer.kt` computes this provenance.

A contribution that carries a preset gives a `Provenance.Preset` instead, which names the preset
(`docs/specs/presets-spec.md` §7). The code does not meet this today. Such a property gets the
contribution's `Provenance.UserDefault`, while the origin in the span of the element that holds it
carries the preset. The `TODO` of `ambientProvenance` marks the work. The tree has the same
deviation for the leaves of a merged `[K: Record]` value (`docs/specs/presets-spec.md` §7).

### 3.5 Source ranges in the spans

Some spans carry a range in the document the view is rendered from, so that a reader can navigate
from the view to the text of the configuration in which a value is written. A span carries such a
range only where its offsets are in that document, and `-1` otherwise. A range in a rule's document,
under these names, would be read as a range in the source document.

- A property span has a `sourceLoc` and a `sourceEndLoc` only when its provenance, after §3.4, is
  `Provenance.Config`. They are the range of the property's name, or for a scalar leaf of a merged
  `[K: Record]` value, the range of its value (§8.1). Every other provenance has none. A schema
  default is written nowhere. A user default and a preset hold their navigation target. A composed
  property has its facts in the spans of its elements. A reframed property has its offsets in the
  rule's document.
- An extension span has a `configLoc` and a `configEndLoc` when the activation is written in the
  configuration, outside every contribution of a rule. They are `-1` for an activation by defaults
  only, and in the frame of a rule.
- An element span has the range of its value when its origin is the configuration. The origin of a
  rule's element carries the element's range in the rule's document.
- An entry span has the range of its value only when its origin is the configuration and its value
  is a scalar. A map composes by key, and the projection merges the mentions of one key into one
  value. A merged value takes its range from the first mention of its key, or a merged record from
  the scalar leaves written in the configuration (§8.1). That mention is not always the one that
  gives the entry its origin. A rule can mention a key first, and a later mention by the
  configuration then gives the entry its origin. A scalar value is the literal of the mention that
  gives the entry its origin.

The functions `sourcePropertyOffsets`, `sourceExtensionOffsets`, `sourceElementOffsets` and
`sourceEntryOffsets` in `EffectiveViewRenderer.kt` compute these ranges.

### 3.6 Poisons

A poison has no value to write, and a placeholder would make the text invalid, or wrong when copied.
So the view leaves out a poisoned leaf or entry, and a `poison` span records it, with its
contributors, its detail and its escapes (§4). The span is at the opening `{` of the enclosing
record, at any depth, or at the opening `[` of the enclosing composed map. It is one character, as
the `removed` and `window` spans are, since what is left out has no token. These are the poisons
that the tree holds as nodes, an `EffectivePoison` leaf and a `PoisonedMapEntry`
(`docs/specs/composable-defaults-spec.md` §6.4).

A conflict that poisons the cell of a whole property, a scalar or a container, leaves the property
out of the tree, so the renderer has nothing to span. Its error, `C-DEFAULT-CONFLICT`, carries the
path of the property, its contributors and its detail (`DiagnosticData.ConflictingDefaults`). The
path is the root's bare block name, the name of each enclosing record property or activated
extension, then the property. A reader of the view resolves the path against the spans of the
rendered property names and extension block names. At the opening `{` of the record that the path
names, it then builds the poison span that the render emits for a node. The path starts with the
bare block name whatever the head of the view, so a reader compares it with the last segment of the
head. The path of a poison under a list element or a map entry is empty, since an element has no
name. The view then shows no marker, rather than a marker at a wrong place. `ownerPath` in
`EvaluatorImpl.kt` builds the path.

The fold of a container property can find a structural poison that its cell does not hold, a
`reset` above a `restrict` or two `restrict`s that collide (`docs/specs/composable-defaults-spec.md`
§5.4 and §6.4). It also leaves the property out of the tree. Its error carries no path, so the view
shows no marker for it.

### 3.7 Two gates

Two gates keep the view faithful to the tree:

1. *Formatter-canonical*: `Formatter.format(text) == text`. `EffectiveViewFormatterCanonicalSpec`
   checks it in `:xdl-lsp`, which depends on both modules, since `:xdl-eval` takes no dependency on
   `:xdl-format`.
2. *Round trip*: evaluating the text against the same registry, with no defaults environment, gives
   the tree again. The two trees agree apart from the poisons that the view leaves out, and the
   second has the configuration's provenance throughout. `EffectiveViewRendererSpec` in `:xdl-eval`
   checks it, comparing the values, the types and the activated extensions, with no provenance, op
   or range. The gate holds for every view whose head resolves (§3.1). The empty defaults
   environment is required, since the text holds the result of the fold already. Evaluated with the
   defaults, it would compose a second time.

The renderer checks neither gate.

## 4. The sidecar

The sidecar is one JSON object, written and read by `EffectiveViewSidecarCodec` in `:xdl-lsp`
through `xdl.json.Json` of `:xdl-json`, the codec of the multiverse manifest too. `:xdl-eval` serializes
nothing, and the `ProvenanceSpan`s of its renderer are plain data. The object holds a header and
the spans. The header is `formatVersion`, `sourceUri`, `sourceGeneration`, `renderedSha256` and
`contextId`, the id of the home context of the source, whose universe the surfaces of the view read
(§5). A reader accepts one `formatVersion` only. The doc comment of
`EffectiveViewSidecarCodec.FORMAT_VERSION` gives what takes a new version. A reader skips a span of
a kind, or with a provenance of a kind, that it has no case for.

Each span has a `kind`, the `start` and the `end` of its range in the text of the view, and the
payload of its kind:

| kind | anchored at | payload |
|---|---|---|
| `property` | the rendered property name | the provenance: `config`, `schemaDefault`, `composed`, `userDefault` with its scope, document, range and layer, or `preset` with the name of the preset and the same fields; the union branch; the range in the source (§3.5); the `declaration` |
| `element`, `entry` | the rendered value of the element or the entry | the origin: `config`, or a `contribution` with its document, layer, rank, scope, range and preset; the op; for an entry, the origins it overrides and agrees with; the range in the source (§3.5) |
| `removed` | the opening bracket of the container | each removed value, with the origins that removed it and added it |
| `window` | the opening bracket of the container | the `WindowClip`: the origins of the floor and of the lock, with the counts left unobserved |
| `poison` | the opening `{` of the enclosing record, or `[` of the enclosing composed map (§3.6) | the name of the omitted property or key, the contributors, the detail and the escapes |
| `extension` | the rendered block name of the activated extension | the range of the activation by the configuration, when one is written in it (§3.5); each `ActivationOrigin` of a rule, its document, range and layer; the `declaration` |

The `declaration` of the `property` and `extension` rows is the place where the name is declared in
the schema (`DeclarationSite`). No other payload has it. `Provenance.SchemaDefault` carries no
location, and the origin of a configuration or a user default names who set the value, not where the
name is declared. A `schema default` chip navigates to it, and the hover names its document (§5).
The renderer emits it for each property and activated extension whose declaration it finds, whatever
the provenance, so that one span carries both links. For a property, it is
`ResolvedProperty.declaredAt` in `declaredIn`. It is taken from the property and not from its scope,
since a property that a trait supplies is declared in the trait's document. For an extension, it is
the range of the declared name (`ResolvedExtension.declaredNameAt`), not `declaredAt`, the start of
the declaration, where a collision is reported. A property of a rule whose trait no scope carries
has none (`EffectiveDefaultsEntry.ownerScope`). The sidecar holds it as a nested `{documentName,
loc, endLoc}` object, since it names a document of its own, where `sourceLoc` and `sourceEndLoc` are
flat. It needs no new `formatVersion`. A sidecar with none reads as no declaration, as a span
without one does, so an older sidecar loses only the link to the schema.

## 5. The effective view in the language server

The language server recognizes a view by its path (`EffectiveViewFiles.isEffectiveViewPath`), as it
recognizes the copies of the defaults of a binary plugin (`PluginDefaultsScratch`). Its class is
`DocClass.EffectiveView`.

- Read only, and never evaluated. The features of the text, such as the semantic tokens, parse the
  view. No context claims it, the server evaluates it as no configuration, and it publishes no
  diagnostic for it. The hover and the goto of a schema name resolve against the universe of the
  source, the context that the `contextId` of the sidecar names. When that context no longer
  exists, they resolve against the fallback context, the home of every unclaimed document.
- No edit. Rename, code actions and formatting decline a view (`DocClass.editable`).
- Provenance from the sidecar. The inlay hints of a view are always on, with no initialization
  option, since they are what a view is for. Each span gets a terse chip (`EffectiveViewInlays`).
  The hover adds the sections of the spans at the cursor below the hover of the schema name under
  it (`EffectiveViewSpans.render`). Goto-definition on a value navigates to the origin of the
  narrowest span that has one (`EffectiveViewSpans.originLocation`). A poison span gets a `⚠` chip
  and a hover at its anchor.
- Goto-definition on a name, such as a property name, the typed head of a record or the block name
  of an extension, navigates to its declaration in the schema. It does so whatever span encloses
  the name. The origins of a name are in its chip and its hover.
- One document lens, which no option gates. While the view is current, the lens reads
  `Effective view of <source basename> (generation N)` and opens the source. The view is stale when
  the cached tree of its source has another version than the one the sidecar records. The lens then
  reads `⟳ Stale — Regenerate`, and runs `xdl.showEffectiveDefinition` on the source.

A chip that navigates starts with `@ `, and a chip that does not navigate has no prefix. The code
does not meet this today for the chip of an element or an entry, which takes the prefix whether or
not it navigates. The `TODO` of `EffectiveViewInlays.compute` states the work.

A `schema default` chip navigates to the `declaration` of its span (§4). A schema default was set by
no contribution, and its declaration is the only origin it has. With no declaration recorded, the
chip has no prefix. A `config` chip with no source range does not navigate to the declaration
instead. "Written here" and "declared here" are two claims, and the `@` must not make the wrong one.
The hover names the declaring document, `declared in <basename>`, for every property that has a
declaration.

Two chips stand for a list of sites, and navigate by one ladder
(`EffectiveViewInlays.siteLadderHint`):

- with no site that resolves, the chip has no prefix, and navigates nowhere;
- with one site, the chip navigates to it;
- with more than one, the chip runs `editor.action.showReferences` over every site, which a client
  shows as a list. Its label part also carries one location. With the initialization option
  `inlayHints.preserveLocations`, a chip navigates by its location and runs no command, so such a
  chip leads to that one location only.

The chip of a composed property reads `composed`, and its sites are the contribution sites of its
value (`EffectiveViewSpans.contributionSites`). They are the location of each element or entry,
and the rules that removed and added each removed value, in fold order, each place once. The
single location of the chip with several sites is the seed of the fold, else the first site.

The chip of an activated extension reads `activated` with no site, `@ config` or
`@ <document basename>` with one, and `@ N activation sites` with more. Its sites are the activation
by the configuration, when it has a range, then the activation by each rule, each place once
(`EffectiveViewSpans.extensionActivationSites`). Its single location is the activation by the
configuration, else the first site. Its hover lists one `activated by <origin>` line for each
activation.

Find-references gives the same sites, from the same functions
(`Coordinator.computeEffectiveViewReferences`). On the block name of an activated extension, it
gives the activation sites. On the name of a composed property, or in the span of an element or an
entry of its value, it gives the contribution sites.

`xdl.explainValue` is a separate command. It explains the defaults that reach one value before the
fold, while the view shows the result of the fold.

## 6. Out of scope

Four things are out of scope, and none is planned: a view with the provenance in comments, rendered
from the same sidecar; a view of several documents; a comparison of two pairs in continuous
integration; and a sidecar that holds the whole trace of a composition.

## 7. What checks the view

The two gates of §3.7 check the renderer. In `:xdl-lsp`, `EffectiveViewSidecarPropertySpec` checks
the round trip of the sidecar over generated spans of every kind. `EffectiveViewCommandSpec` and
`EffectiveViewClientWriteSpec` check the write of the pair and its delivery (§2), and
`EffectiveViewSurfacesSpec` the surfaces of §5 through the server.

## 8. The effective tree read by tooling

A tool reads the effective tree as well as the view. It searches the tree for the node under a
cursor, and it maps a node it reaches to a range in a document. This section states the ranges of
the nodes, which the evaluator and the projection of a composed value give them, and the rule that
such a walk follows.

### 8.1 Ranges

A node of the tree with a range is an `EffectiveNode`. Its `loc` and `endLoc` are offsets in UTF-16
units into the `.xdl` document that the node comes from. They are `-1` for a node that no source
spells, such as a value from a schema default. A search for the node under a cursor looks for the
smallest node that encloses it, and descends into a node only when the node's range holds the
cursor. So the range of a node holds the range of each child that a search reaches through it. The
doc comments of `EffectiveRecord`, `EffectiveProperty` and `EffectiveExtension` give the range of
each kind of node.

A ghost is a property with no name in the document, whose `nameLoc` is `-1`
(`EffectiveProperty.nameLoc`). A schema default and a rule's default are ghosts, and so is a leaf
that a merge built, except a scalar leaf written in the configuration (below). The value of a ghost
does not always have a range in the document. The value that a rule placed keeps the offsets of the
rule's document. A record that only defaults made present spans its enclosing block, a range of the
document that holds other text.

A composed value is built by a fold, from contributions in several documents. Its node and the nodes
in it take their ranges by these rules:

- A composed list or map spans the value written in the configuration for its property, an op record
  or a literal. It has `-1` when the property is not written in the configuration. Each element
  keeps the range of its value, in the document of its origin.
- The key of an entry of a composed map is the key of its first mention, in the order of the fold,
  lowest priority first (`foldMap` in `ContainerFold.kt`). Its range is in the document of that
  mention, which is a rule's document whenever the fold keeps a mention of the key by a rule.
- The value of an entry keeps its range when it is a scalar, in the document of the mention that
  won. A nested list or map spans the key of its entry (`buildCleanMapEntry`).
- A merged record, the value of a `[K: Record]` key, has no single body to span, since its leaves
  can come from several documents. It spans the envelope of its leaves that have a range, or the key
  of its entry when none has one (`recordMergeHostRange`). The envelope holds each of those leaves,
  as the search requires.
- A scalar leaf of a merged record that is written in the configuration has the range of its value
  as its name range, since the fold keeps no name range for a merged leaf (`mergedLeafNameRange`). A
  cursor on the value then finds the leaf. A scalar leaf written in a rule keeps `-1`, and not the
  range of its value. That range is in the rule's document, and in the current document it would
  match a cursor on other text. Every other leaf of a merged record is a ghost.
- An entry of a plain map, from a lone `seed`, spans its key and its value, since a search tests the
  range of an entry before it descends into its value. A nested list or map in it spans its own
  written range, since the range of its key does not hold the text of the container. A record in it
  spans its block, and its leaves keep the name ranges they were written with, in the document of
  the `seed` (`plainMapEntries` and `plainRecordValue` in `ContainerProjection.kt`).

The projection gives no range today to a container leaf or a record leaf of a merged record that is
written in the configuration. The `TODO` of `buildRecordLeafProperty` in `ContainerProjection.kt`
marks the work.

### 8.2 The config-origin rule

A walker that maps the nodes it reaches to ranges in the document it serves follows two rules:

- It skips a ghost, and the value of the ghost with it.
- It reads the children of a list or a map with `children(configOriginOnly = true)`, which leaves
  out the elements and the entries that a rule contributed (`EffectiveValueChildren.kt`).

A node that a rule contributed keeps the offsets of the rule's document, and nothing in the tree
marks them as foreign. Nothing fails when a range is built from such an offset in the current
document. The range covers other text, and the walker returns a location, a hover or an edit at a
wrong place. A walker whose result is a count, a rendering or the read of a value follows neither
rule, and reads the whole composed result.

The filter keeps every element of a plain list or map, whose origins are all the configuration
(`EffectiveSequence.origins`). A plain container that a rule's lone `seed` gave is the value of a
ghost, or of an element or an entry whose origin is the rule, and the walker has skipped either
already. The filter also keeps the value of an entry with no single origin, a nested fold
(`docs/specs/composable-defaults-spec.md` §6.5). The walker's next call of `children` filters the
elements of that value.

The code does not meet this rule today for a composed map entry whose key a rule mentions first. Its
key carries the rule's offsets (§8.1). So does a nested list or map that spans the key, and a merged
record with no scalar leaf written in the configuration. The filter keeps such an entry when the
configuration gives it its origin, and keeps a nested fold always, so a walker that follows the rule
still reaches the rule's offsets. The `TODO` of `children` in `EffectiveValueChildren.kt` marks the
work.

The key of a poisoned entry of a composed map is the key of its first mention too (§8.1), and the
entry has no origin, since the value of its key did not resolve. So nothing tells a key written in
the configuration from a key of a rule's document. A walker that finds the node under a cursor
then reads such a key whenever it has a range, and a key in a rule's document can hold the offset
of the cursor. The second `TODO` of `EffectiveValueFinder.find` in `:xdl-lsp` marks the work.

Three walkers of `:xdl-lsp` give a range at a wrong place today:

- The hints of the Defaults class read the elements and the entries that a rule contributed, with
  no filter. Their hints are placed at offsets of the rule's document, clamped into the
  configuration. The first `TODO` of `InlayHintProvider.compute` marks the work.
- The search of the record that a diagnostic's range names descends the value of a ghost. A record
  that a rule placed there can carry offsets of the rule's document equal to that range, and is then
  matched in place of the written record. The quick fix of a missing property then offers nothing.
  The `TODO` of `RecordPropertyInsertion.findRecordByRange` marks the work.
- Find-references and rename read the name range of a property as the range of its name. The name
  range of a scalar leaf of a merged `[K: Record]` value is the range of its value (§8.1). The walk
  then reports the value as an occurrence of the property, and a rename rewrites it. Whether the
  walk or the name range of a merged leaf changes is open. The `TODO`s of `ResolvedRefs.collect` and
  of `EffectiveValueFinder.find` state the case.
