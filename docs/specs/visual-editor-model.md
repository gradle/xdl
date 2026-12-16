# The visual editor model (spec)

The visual editor is a Text and Visual pair, which a client can also show side by side. The client's
UX is not part of this spec. The language server plans the edits, and the client applies them. A
display name comes from a leading `# heading` in the `///` docs. Settings documents, with their
defaults and presets, are in scope.

This spec covers the read side: the model that a client renders. Edit planning (`xdl.planEdit`) is
in `visual-editor-edits.md`.

## 1. Why a model of its own

The effective definition is not enough to drive an editor:

- The partial tree omits a property whose value failed validation. Only a located `EvalError` on the
  written value shows that the property exists.
- The tree does not contain an optional property that is not set, a required property that is
  missing, or an applicable extension that is not active. A missing required property exists only as
  a `C-MISSING-PROPERTY` error, ranged over the whole block.
- A defaulted node has `nameLoc == -1`, and its nested offsets index the rule's document.

The model is a join of four inputs, computed per node:

| input | gives |
|---|---|
| the schema scope (`ExtensibleScope.declaredProperties`, `SchemaRegistry.extensionsFor`) | every property and extension that the body can have, in declaration order |
| the written AST (`xdl.data.ast`) | what is written in this document, with ranges, also where the value is invalid |
| the effective tree (`EffectiveDefinition`) | the values and their provenance |
| the diagnostics (`EvaluationResult.errors`) | the invalid and missing states, by range |

## 2. Modules

| module | contents | deps |
|---|---|---|
| `:xdl-editor-model` (`lsp/xdl-editor-model`, KMP) | the model and the edit ops as plain data classes, and their JSON codecs (`EditorModelJson`, `EditOpJson`) | `:xdl-json` (api) |
| `:xdl-editor-core` (`lsp/xdl-editor-core`, KMP) | `EditorModelBuilder` (this spec), the edit planner (`visual-editor-edits.md`) and `EditBatch`, its batch of ops | `:xdl-editor-model` (api); `:xdl-conventions`, `:xdl-text`, `:xdl-schema`, `:xdl-data`, `:xdl-eval`, `:xdl-defaults`, `:xdl-lsp-core` |
| `:xdl-lsp-planner` (`lsp/xdl-lsp-planner`, JVM) | the server side of the model and the plans as `PlannerServerExtension`, a server extension: the commands `xdl.editorModel`, `xdl.editorModelDump`, `xdl.planEdit` and `xdl.planEdits` (`visual-editor-edits.md` §1) | `:xdl-lsp` (its `xdl.lsp.extension` point), `:xdl-editor-core` |
| `:xdl-lsp-editor` (`lsp/xdl-lsp-editor`, JVM) | the visual editor's own server side: the notification `xdl/editorModelChanged` (§12) as `EditorServerExtension`, a server extension | `:xdl-lsp`, `:xdl-lsp-planner`, `:xdl-editor-core` |
| `xdl-lsp-extension` (`platforms/dsl/xdl-lsp-extension`, JVM) | the server extension of the Gradle integration (`intellij-lsp4ij-plugin.md` §4.9), with the class fields of the model (§5.1) as `ClassRefSlotsAdapter`, the `ClassRefSlotsProvider` of `:xdl-lsp-planner` | `:xdl-lsp`, `:xdl-lsp-planner`, `:xdl-editor-core`, `:xdl-editor-model` |

The first two modules are in the core build with `jvm()` and a bare `js()`, as the rest of the
portable core is. A browser page can then run the builder and the planner in-process, as the
playground does (`:playground`). The tests are JVM-only (kotest), by the repository's testing
rules. The tests of the builder and of the planner use goldens (§7,
`docs/specs/visual-editor-edits.md` §5). Each module declares its dependencies in its
`build.gradle.kts`, whose comments say what it takes from some of them.

The server support is separate from the language support. `:xdl-lsp` has no editor knowledge and no
dependency on these modules. Its `xdl-lsp` image carries `:xdl-lsp-planner` and the two modules it
runs, through a configuration that only the image reads, so that agents reach the planner through
`xdl-lsp-client` (`edit-planner-for-agents.md` §4.2); the image has no other part of the editor.
`:xdl-lsp` has an extension point, `xdl.lsp.extension.ServerExtension`, which it finds with
`ServiceLoader`. The doc comment of `ServerExtension` states what an extension can do. The
planner's extension, `PlannerServerExtension`, does two of these things:

- it declares its commands, which the server advertises only while the extension is present;
- it reads the document of a command through the view that the server passes to the call. The view
  gives the text, the parse, and the universe, defaults and presets that the server evaluates the
  document with.

The editor's extension, `EditorServerExtension`, declares no command and does two others:

- it is called when the server evaluates an open config again with no edit of its own;
- it reads its initialization option and sends its notification (§12).

The IntelliJ plugin bundles the jars of `:xdl-lsp-editor` with the server's jars. The server of a
Gradle distribution with XDL support carries those of `:xdl-lsp-editor` and of `xdl-lsp-extension`, and
the plugin starts it where the project's Gradle has one (`intellij-lsp4ij-plugin.md` §4.2). Without
the jars of `:xdl-lsp-editor`, the server sends no notification, and without those of
`xdl-lsp-extension`, the model has no class fields.

Each of the three extensions announces what it serves at `initialize`, as a feature with a version
(`docs/specs/language-server.md` §7). The planner announces `editPlanner`, whose version is that of
its commands and of the wire forms of the model, the ops and the plans, since the model carries no
format marker of its own. `:xdl-lsp-editor` announces `editorModelChanged`, the notification of §12,
and `xdl-lsp-extension` announces `classRef`, for the class fields of §5.1 and the completion marker.
The names and the versions of the first two are `EditorFeatures` in `:xdl-editor-model`. A client
gates each part of its editor on the feature that serves it (`intellij-lsp4ij-plugin.md` §4.13).

## 3. The model

```text
EditorModel(state, root?, textSha?, roots, rootPresets)
                                     // textSha: SHA-256 hex of the UTF-8 text, set by the server
                                     //   (visual-editor-edits.md §1); the builder leaves it null
                                     // roots: the roots switchRoot offers, RootChoice(rootName,
                                     //   spelling, displayName?, summary?) (visual-editor-edits.md §6.1)
                                     // rootPresets: the root-headed presets (§9)
Node(
  id,            // the path: "" for the root, then contributionsJson's grammar:
                 //   javaVersion, resources.cpu, dependencies.implementation[1], environment["APP_MODE"].
                 //   A removed element or entry (below) and an op (§8.3) have ids outside it
  kind,          // ROOT | PROPERTY | EXTENSION | ELEMENT | ENTRY | RULE (§8.2) | OP (§8.3)
  name,          // the schema name (the block name for roots and extensions); `[i]` for a list element,
                 //   `[<key literal>]` for a map entry (`["APP_MODE"]`, `[:fast]`, `[1]`)
  displayName?,  // the docs' leading `# heading`; a record list element takes its record's
  docs?,         // the schema's docs for the property, root or extension, or a rule's own docs
                 //   (§8.2), without that heading
  summary?,      // the docs' first paragraph on one line: up to a blank line, and not into a code
                 //   fence, list, quote or heading; null when the docs open with one of these.
                 //   Clients show it in a tooltip and in collapsed views, and the full docs on expand
  state,         // see §4
  type,          // label (renderTypeName) + control (§5), and optional: true for a property
                 //   declared `x: T?` (the label has no `?`)
  value?,        // the literal text of a scalar value, as it is written in .xdl
  branch?,       // for a union-typed node with a value: the label of the branch it resolved to, in
                 //   resolvedBranch()'s vocabulary (visual-editor-edits.md §6.1)
  source?,       // where the value comes from (§6)
  written?,      // the range of the assignment in this document (name to value)
  writtenValue?, // the range of the written value
  declaredAt?,   // the schema declaration that the name refers to, Location(document, range):
                 //   a property's name in its declaring document (a trait's, when a trait supplies
                 //   it), an extension's type name, the root's block name. Absent on elements,
                 //   entries, rules and ops, and on a declaration that the registry synthesized.
                 //   A client's Go to Declaration opens it for a node that is not written in this
                 //   document. For a name written in this document, a client with a server asks the
                 //   server at the name instead (visual-editor-ux.md §3a)
  diagnostics,   // the errors whose range is in this node's written range, and on a MISSING
                 //   property the C-MISSING-PROPERTY error that reports it; the root and an
                 //   extension outside a rule body have none (below)
  warnings,      // the W-class warnings that this node holds (§11)
  children,
  plane?,        // a live list element's plane: PREPEND | SEED | APPEND (visual-editor-edits.md §7.1)
  removable,     // a live element or entry that removeElement applies to, an item of a written
                 //   op's payload, or an op that removeOp applies to (visual-editor-edits.md §7.1,
                 //   §8.3a and §8.3b)
  restorable,    // a REMOVED element or entry that this document's remove dropped
                 //   (visual-editor-edits.md §7.1)
  restriction?,  // the source of a lower layer's restrict that seals a composed list or map (§6)
  ruleSlot,      // a quotation slot (§8.1)
  heads,         // on a quotation slot, the head choices of a rule (§8.1)
  ops,           // on an OPS container, the ops that addOp can add (§8.3)
  container?,    // the shape of a list or map, VALUE | OPS (§6)
  rule?,         // on a RULE node, its head and what the head resolves to (§8.2)
  activatedBy?,  // on an extension that a default or a preset's bundle activates, that activation (§6)
  activatedByPreset?, // the preset of that activation (§6)
  presets,       // the presets that apply at this node (§9)
  presetApplied?,// the preset that this node's written value invokes (§9)
  invokedPreset?,// the preset that a value invokes where presetApplied cannot say so, read-only (§9)
)
```

A refresh that does not move a node gives it the same id, so that a client keeps its selection. A
list element's id is its position, which an element added or removed before it moves.

The root's `diagnostics` are empty, and so are those of an extension outside a rule body. An error
in the root body that no other node's written range holds, such as an error on an unknown property,
is then on no node of the model, and neither is such an error in the body of such an extension. A
warning that no node holds is on the root (§11). Whether the root and such an extension should hold
every error in their range, only the errors that no other node holds, as for the warnings, or none,
is an open question for the team.

A `MISSING` property's `C-MISSING-PROPERTY` error covers the whole block that misses it, so the
model finds the error by the property it names, within that block. A required leaf of a record that
is not written in this document, such as a record that a rule projects, holds only the error about
that leaf. The code does not meet this today: such a leaf holds every missing-property error of the
document about a property of its name (the `TODO` at `EditorModelBuilder.build`).

`SplitDocs` in `:xdl-editor-core` splits the docs into the `displayName`, `docs` and `summary`.

A list-typed property's node has one `ELEMENT` child for each effective element, in effective
(post-fold) order, with the id `<property id>[i]`. A map's node has one `ENTRY` child for each
entry, with the id `<property id>[<key literal>]`. A child's type is the element type or the value
type. A child has its own value, source and state:

- An element of a composed container has the origin that placed it. This is `CONFIG`, or the
  contributing layer as `USER_DEFAULT` or `PRESET`, with the rule's location.
- An element of a plain container takes the container's origin.

A record element or entry has its record's properties as children, as a record property has.
`declaredAt` is set whether or not the node is written in this document. The dump (§7) does not
print it, and `EditorModelRangesSpec` asserts it. `written` and `writtenValue` are set only for what
is written in this document, because a contributed element's offsets index its origin document.

A map entry whose record value merges several contributions takes its source from the origin that
the evaluator gives the entry. An entry that the evaluator gives no single origin has the source
`COMPOSED`. An entry whose key is written in this document has the state `SET_HERE`, and the source
`CONFIG` when the evaluator gives it the configuration's origin, also when its record merges the
leaves of a lower layer. Those leaves then show `INHERITED`. Whether such an entry's source should
be `COMPOSED`, since its value merges several contributions, is an open question for the team.

The elements and entries that a `remove` dropped follow the live ones. Each has the state `REMOVED`,
the removed value for a list element, and the source that added it. A removed list element has the
id `<property id>[removed:k]` (the k-th removed element) and the name `[removed]`. A removed map
entry has the id `<property id>[removed:<key literal>]` and the key literal as its name. These ids
are not paths into the effective value.

The `state` of the model is `CURRENT` or `NO_DEFINITION`. `NO_DEFINITION` is for an empty document,
several top-level bodies, and an unknown or shared block name, and the model does not tell these
apart. The `NO_DEFINITION` model of an empty document (no top-level body, comments aside) still has
`roots` and `rootPresets`: the roots and root presets that the document can start with
(`visual-editor-edits.md` §6.2). Any other `NO_DEFINITION` model has neither. The dump of a model with
no definition is the state. For an empty document, its `roots:` and `root presets:` lines follow the
state (goldens: `editor-scenarios/empty-documents.yaml`).

A document that does not parse does not reach the builder. The server fails `xdl.editorModel` for it
with `RequestFailed`, as for a document that is not an open configuration
(`PlannerServerExtension.shownModel` in `:xdl-lsp-planner`). The client then has only the last model
that it received. The server refuses an edit planned on that model with `ContentModified`, since the
model's `textSha` is that of an older text (`visual-editor-edits.md` §1). Whether a client shows
that model read-only is an open question for the team.

The leaves of an inherited record element or entry are the element's leaves. The evaluator evaluates
a value written in a default for a container as a written one, so its leaves have `Config`
provenance. The model shows these leaves as `INHERITED`, with the element's source.

The ranges are half-open, `[start, end)`, in UTF-16 offsets into the document. UTF-16 is the unit
of `Loc`, of LSP positions and of IntelliJ documents.

`xdl.editorModel` answers the model as a JSON object, in the wire form of `EditorModelJson` in
`:xdl-editor-model`, which holds the rules of that form. A field has the name of its property,
except the `nested` of a class reference (§5.1), and a control has a `kind`. A field that is null
or at its default value is left out, an enum constant is written by its name, and a range is
`[start, end]`. The server adds the `format` marker. The sections below give the wire form of some
fields as examples.

## 4. Node states

| state | when |
|---|---|
| `SET_HERE` | it is written in the document, and the effective tree has it with `Config` provenance (or has a composed value with config elements) |
| `INHERITED` | the effective tree has it from a schema default, a user default or a preset, and it is not written in the document. Also a record leaf inside a composed map's value that is written in no contribution and that has a schema default: the tree leaves that fallback implicit |
| `INVALID` | it is written in the document, the effective tree omits it, and an error is in its written range |
| `NOT_SET` | optional, not written, and nothing contributes |
| `MISSING` | required, not written, and nothing contributes (the block has `C-MISSING-PROPERTY` for it, except in the schema views of §10 and §13, where nothing is written) |
| `CONFLICT` | the value is poisoned: incomparable contributions disagree (a map entry in this state has no value) |
| `AVAILABLE` | an extension that applies to the body and is not active |
| `ACTIVE` | the root, and an active extension (written here, or activated by a rule) |
| `REMOVED` | a list element or map entry that a `remove` dropped from a composed container |

## 5. Controls

The control comes from the property's declared type:

| type | control |
|---|---|
| `Bool` | `BOOL` |
| `Int`, `Float` | `NUMBER(min?, max?)`; `slider` when `Int` with `it in lo..hi` and `hi - lo <= 200` |
| refinement `it in lo..hi` / comparison | `NUMBER` with the bounds (`<` and `>` exclusive; `<=`, `>=` and a range inclusive); `==` gives `CHOICE` of its one value |
| refinement set membership | `CHOICE(values)` |
| `String`, `Symbol` | `TEXT(symbol, pattern?, minLength?, maxLength?)`: `pattern` from a `matches` refinement, the lengths from a `length` one |
| union | `UNION(branches)`: for each resolved branch its `label`, `displayName?`, `summary?` and `shape` (`RECORD`, `SCALAR`, `LIST`, `MAP`); see `visual-editor-edits.md` §6.1 |
| record | `RECORD` (children) |
| `[T]` | `LIST(element control)` |
| `[K: V]` | `MAP(key control, value control)` |
| extension | `EXTENSION` (children) |

### 5.1 Class references

A `TEXT` control of a symbol can have `classRef: {supertype?, nested?}`. The field marks a slot that
names a JVM class by its fully-qualified name as written in Java source. A client can then offer the
classes that can go there, and writes `:<qualified name>`:

- `supertype` is the fully-qualified name of the type that an offered class must extend or
  implement. When it is absent, or names a type that the client cannot find, the client offers any
  class.
- `nested: false` takes only top-level classes. It marks a slot whose name must be loadable as
  written, which only the name of a top-level class is.

The field is absent on every other control. A client without class information ignores it and shows
a plain field, as the web pane does.

The schema language has no type for a class reference. `EditorModelBuilder` therefore asks a
`ClassRefSlots` that the host supplies, and asks only for a property whose value is a symbol or a
list of symbols. It puts the answer on the property's field, and on the fields of its elements and
ops. The default `ClassRefSlots` names no slot. The server extension of the Gradle integration supplies
one: `ClassRefSlotsAdapter` in `xdl-lsp-extension` is the `ClassRefSlotsProvider` that `:xdl-lsp-planner`
finds with `ServiceLoader`, over the reading of `ClassRefs` in the same module. It names the slots
that are declared with the Gradle bootstrap's `ClassRef`, or with its `PluginClassRef` and
`ReactionClassRef` aliases.
`intellij-lsp4ij-plugin.md` §4.9 says how it recognizes them and what each takes. The dump shows a
class reference as `[class <: <supertype>, top-level]`.

## 6. Sources

The source is `Source(kind, layer?, preset?, at?)`, with `kind` one of `CONFIG`, `SCHEMA_DEFAULT`,
`USER_DEFAULT`, `PRESET` and `COMPOSED`. `at` is a `Location(document, range)`:

- for a user default, the rule's assignment;
- for a preset, the preset's definition;
- for a schema default, the property's declaration (`ResolvedProperty.declaredIn` and `declaredAt`).

The provenance does not name the contributor (the plugin id). Adding it is a separate, additive
change to `:xdl-eval`.

The evaluator composes a container property when a defaults cell exists for it, or when an op record
is written in the document. Its provenance is then `Composed`. The evaluator marks `Composed` by the
structure of the contributions, and not by their layers: more than one contribution, or one that is
not a lone `seed` (`docs/specs/composable-defaults-spec.md` §8). The model shows the source
`COMPOSED` only when the result shows the composition. The model gives a composed container one of
these sources instead:

- `CONFIG`, when the property is written in the document and everything that the model shows comes
  from this document. The conditions for this are in the list below.
- one layer's source, when every contribution comes from that one layer: the live items, the
  removals and a seal. A lone `seed` from that layer is the same. When the contributions are all
  of one preset, the source is `PRESET`, with the preset's name. The code does not meet this today:
  it gives such a container the source `USER_DEFAULT` with the preset's name, so a client labels
  it as the layer's default over elements labelled with the preset (the `TODO` at
  `EditorModelBuilder.build`).

The model shows a written, composed container as `CONFIG` when all of these hold:

- every live element or entry has the `Config` origin;
- a record value of an element or entry has only config and schema-default leaves. A leaf from a
  user default or a preset, merged into an entry written in this document, keeps the container
  `COMPOSED`;
- no element or entry was removed, since a `REMOVED` child always names another source;
- no element, entry or leaf is poisoned;
- no lower `restrict` clipped this document's contributions.

A seed of this document's that replaces a lower seed leaves only this document's result. So does a
`reset` of this document's that floors the lower contributions. The source of such a container is
`CONFIG`, also when the result is empty. Without a written value, the source stays `COMPOSED`.

A list or map node, and a union-typed node whose value is a list or a map, has a `container` field
that says which of two shapes it is:

- A `VALUE` container is an instance. The model shows the fold of every contribution as its elements
  or entries (this section).
- An `OPS` container is a list or map property of a rule body, written or not. It is a
  contribution, and the model shows it as its ops (§8.3). A list or map under an item of an op's
  payload is an `OPS` container too.

The field is absent on every other node. It is absent too on a quotation slot (§8.1), an op and an
item of an op's payload (§8.3), a removed element or entry (§3), and a union-typed property of a
rule body.

Different rules edit the two shapes (`visual-editor-edits.md` §7, §8.3a and §8.3b). A client chooses
by the shape, and not by what the children are. A union-typed node whose value is in the union's
list or map branch is a `VALUE` container. Its children are that branch's elements or entries, built
as a plain list's or map's are. The branch's control is in `Control.Union.Branch.control`
(`visual-editor-edits.md` §6.1), and the dump shows that control after the branch's label
(`[] list` for a list of `String`). A payload item of a rule's container op (§8.3) in such a
branch shows no items.

An extension outside a rule body that a default or a preset's bundle activates has `activatedBy`,
the `Source` of that activation. An extension of a rule body (§8.3) has none, also when a preset
activates it. The source is read in one of two ways:

- When the evaluator reports origins for the activation, the source comes from them. It is the
  preset whose layer has one of those origins, named by the activation's cells in that layer. This
  is the nested preset that a root preset's body invokes (`deps`), and not the root preset that
  carries it (`stack`). When no preset's layer has an origin, the source is the default that the
  first origin names. The evaluator reports them for an extension that is not written in this
  document, and for one that it activates by its block name.
- When the activation is written in this document as the invocation of a preset, the evaluator
  reports no origin. The source then comes from the bundle of the root preset that this document
  applies, when that bundle activates the extension.

An extension that a default also activates has `activatedBy` whatever is written in this document.
The code does not meet this today where this document invokes a preset at that extension. The
evaluator reports no origin there (the `TODO` at `EffectiveExtension.activationOrigins` in
`:xdl-eval`), so the extension has no `activatedBy` unless the applied root preset's bundle activates
it.

The dump shows it as `activated by (settings preset 'deps')`. For a preset's activation, the node
also has `activatedByPreset`: that preset as the `PresetChoice` a picker shows it with (display
name, head). On the wire, `EditorModelJson` writes `activatedByPreset` as an array whose only item
is that choice, as it writes a node's `presets` (§9), and reads back the first item of the array.
Whether the wire form should be the choice itself, an object, is an open question for the team.

This document cannot deactivate such an extension when it is not written in it
(`docs/specs/visual-editor-edits.md` §2.1, whose refusal names the preset). An unwritten one has no
`presets` (§9). A written one does not offer the preset that the bundle already applies to it,
since invoking it again would apply its contribution twice.

A composed list or map that a lower layer's `restrict` seals has `restriction`. This is the `Source`
of that `restrict` (its layer, document and range), read from the fold's `sealedBy`, whether or not
the `restrict` has clipped anything yet. Nothing that this document adds to such a container takes
effect. A client therefore shows the container and its contents read-only, with "restricted by
<layer> default (<document>)" at the row. The planner refuses the container's ops and names the
restriction (`visual-editor-edits.md` §7). The dump shows it as `restricted by (<source>)`.

The source of a preset's `restrict` has the kind `USER_DEFAULT`, with the preset's name in
`preset`, so the dump labels it as the layer's default. Whether it should name the preset, as the
source of a preset's contribution does (`docs/specs/presets-spec.md` §7), is an open question for
the team.

## 7. Goldens

The goldens are in `lsp/xdl-editor-core/src/jvmTest/resources/editor-scenarios/*.yaml`, one file for
each topic, in the format of the doc comment of `EditorModelGoldenSpec`, which also holds their
defaults `hosts`:

```yaml
schemas:
  - name: s.xdls
    text: |
      root T { t { n: Int = 1 } }
cases:
  - name: a schema default is inherited
    config: |
      t {}
    model: |
      t  root T  ACTIVE
        n: Int  INHERITED  = 1  (schema default)
```

The elements print under their container, and a removed element prints last:

```text
tags: [String]  SET_HERE  (composed)
  [0]: String  INHERITED  = "q"  (plugin default)
  [1]: String  SET_HERE  = "c"  (config)
  [removed]: String  REMOVED  = "p"  (plugin default)
```

The dump has one line for each node. The line has these parts, in this order:

1. the indentation, by depth;
2. `name: type`. For a root or an extension, it is the block name and the kind. For a list element
   it is `[0]: String`, and for a map entry `["APP_MODE"]: String`;
3. the display name in quotes;
4. the state;
5. ` = <value>` for a scalar. A union-typed node with a value shows its branch before the value: ` =
   Float 2.5`, ` = Coords` for a record, ` = []` for a list;
6. the source in parentheses;
7. the control, when it is not the plain control of the type: `[slider 8..25]`, `[choice :a :b]`. A
   union's control lists the branches with their display names: `[union Coords "By point" | String |
   [] list]`;
8. for an element or entry, its facts of `docs/specs/visual-editor-edits.md` §7.1 in braces, when
   it has any: `{append removable}`, `{seed}`, `{restorable}`.

The summary follows on an indented `~ <summary>` line, which ends in `[more]` when the docs continue
after it. Then each diagnostic is on an indented `! <message>` line. When the model offers more than
one root, a last line `roots: <spelling> "<display name>", …` lists them.

## 8. Rules and presets

The edits on these nodes are in `visual-editor-edits.md` §8.

A *quotation slot* is a property whose declared type is `[default]` or `[String: default]`, optional
or not. `[default]` is a list of anonymous defaults rules, and `[String: default]` a map of named
rules, the presets. Settings documents and plugin descriptors hold quotation slots. A rule body
cannot assign one (the closure rule), so a slot is always a property of a root.

### 8.1 The slot

The slot is a usual `PROPERTY` node, with two additive fields:

| field | meaning |
|---|---|
| `ruleSlot: true` | the declared type is a quotation slot. Clients sort these nodes after the other children of their parent. The model keeps the declaration order |
| `heads: [HeadChoice]` | the candidates of the head picker for a rule in this slot (below) |

Its children are `RULE` nodes, one for each element (`[default]`) or entry (`[String: default]`)
that is written in the document, in written order. A slot is never composed, because a quotation has
no composition algebra. What is written in the document is therefore the whole value. A rule whose
head does not resolve is still a node, although the effective tree omits it. The slot's value is not
shown (`value` stays null).

`HeadChoice(kind, spelling, qname, displayName?, summary?)` is one choice for each declaration that
a head can name, with `kind` one of `ROOT`, `EXTENSION`, `RECORD`, `TRAIT` and `PRESET`:

- `spelling` is the head that resolves to that declaration and to no other. For a root or an
  extension, it is the block name, else the type name, else the qualified name. For a record or a
  trait, it is the simple name, else the qualified name. A declaration with no such spelling is left
  out. The resolution is that of `RuleHeads` (`ruleHeadMatchesFor`, `absoluteMatch`), which
  completion uses too. The picker therefore offers only heads that resolve.
- A `[default]` slot offers roots, extensions, records and traits. It does not offer the
  quotation-only traits, since a rule cannot assign anything through one. The `TRAIT` choices also
  combine. A client can join several trait spellings with ` & ` into an intersection head (`Named &
  Versioned`), and the planner validates the combination.
- A `[String: default]` slot offers roots, extensions and records, since a preset head is concrete.
  It then offers every live preset that the defaults composition has (`PresetTable`, without the
  shadowed and poisoned names), as `PRESET` choices. The `qname` of a `PRESET` choice is the scope
  that the preset resolves to. A preset's own name cannot be its head, since that is a cycle. The
  client leaves the rule's own name out, and the planner refuses it.
- `displayName` and `summary` come from the declaration's docs (§3). A preset's come from its own
  `///` docs.

The order is roots, extensions, records, then the traits (in a `[default]` slot) or the presets (in
a `[String: default]` slot). Each group is in the registry's order.

### 8.2 The rule

A rule is a node of `NodeKind.RULE`, and a child of its slot:

| | `[default]` rule | preset |
|---|---|---|
| id | `<slot id>[i]` (the written index) | `<slot id>[<key literal>]` (`presets["fast"]`) |
| name | `[i]` | `["fast"]` |
| state | `SET_HERE` | `SET_HERE` |
| `written` | the rule's range | the entry's range, key to value |

The additive field `rule: RuleInfo(head, headRange, preset?, headDisplayName?, target?, problem?)`
holds:

- `head`: the head as written, with the components joined with ` & ` (`javaLib`, `a.Dep`, `Named &
  Versioned`).
- `headRange`: the range of the head in the document.
- `preset`: for a preset, its name (the entry's key, unquoted).
- `target: RuleTarget(kind, qname, via?)`: what the head resolves to. `kind` is `ROOT`, `EXTENSION`,
  `RECORD`, `TRAIT` or `TRAITS`. `TRAITS` is an intersection, and its `qname` is the members' qnames
  joined with ` & `. A preset head can name another preset (`presets-spec.md` §17.3). It then has
  the kind and qname of that preset's scope, and `via` is that preset's name.
- `headDisplayName`: the display name (§3) of the target declaration, so that a client can show
  "Java library" for `javaLib`. It is absent for an intersection.
- `problem`: why the head does not resolve, when it does not. This is the composer's message when
  the caller passes the composer's errors. Else it is the model's own message: unknown, ambiguous, a
  trait at a preset head, or a repeated component. `target` is then null, and the rule has no
  children.

The rule's own `///` docs (on the element, or on the preset's map entry) give the node's
`displayName`, `docs` and `summary`, by the heading rule of §3. Its `diagnostics` are the messages
in its written range, which are the head's problems and those of its body. A rule's state is always
`SET_HERE`. A head that does not resolve is a `problem`, not a state.

### 8.3 The rule body

The rule's children are the properties and extensions of the head's scope, as a record body's are.
They have the ids `<rule id>.<name>`. They follow the rule's own text, and not the effective tree of
the document:

- For a root, extension or record head, they are its declared properties, then the extensions that
  apply to it. For a trait or intersection head, they are the union of the traits' properties, and
  no extensions.
- The quotation slots are left out, since a rule cannot assign one.
- A property written in the rule is `SET_HERE` with the source `CONFIG`. It is `INVALID` when an
  error is in its range and the rule's display tree omits it.
- A property not written in the rule is `NOT_SET`, whatever its default or requiredness. A rule
  holds only what is written in it, so no node in a rule body is `MISSING`, and only the nodes below
  are `INHERITED`.
- An extension written in the rule is `ACTIVE`, else `AVAILABLE`.
- A written record value has the record's properties as children, by the same rules. A union value
  names its `branch` when the rule's display tree resolves it.

#### Container ops

A container property in a rule body is a contribution, and not a value. Its effective result depends
on what it composes with. Its node therefore has no element children. Its children are `OP` nodes
(`NodeKind.OP`), one for each op written in the rule:

| written | op nodes |
|---|---|
| a literal `[…]` / `[k: v]` | one op `seed` |
| an op record `{ append […], remove […] }` | one for each op, in written order, named by the op (`seed`, `prepend`, `append`, `remove`, `reset`, `restrict`, `put`, `sort`) |

An op node has the id `<property id>{k}`, such as `defaults[0].tags{1}` for the k-th op as written.
This id is not a value path. The op node's name is the op, its state `SET_HERE`, and its type the
container's.

The op node's children are the payload as written:

- `ELEMENT` nodes `<op id>[i]` for a list payload. The payload of a map's `remove` lists keys, so it
  is a list payload.
- `ENTRY` nodes `<op id>[<key literal>]` for a map payload.

Each payload item is `SET_HERE` with the written value, and `removable`. A record value has its
properties as children. A union-typed item has its `branch`, as an element of a value container has.
This is the branch that its written value evaluates to against the union. An item whose value the
type rejects has no branch.

The op nodes are the container's items (`visual-editor-edits.md` §8.3b). Each op node is
`removable`, and a client can move it among the ops. The container's `ops` field lists the op names
that `addOp` can add:

- each op of the type, also an op that the container already has, since an op record can repeat one;
- the seed-setting ops `seed`, `reset` and `restrict` only while the container has none of them,
  since an op record takes at most one.

The dump shows the field as `ops: append, remove`.

The ops of a map are listed without `sort`, which the evaluator takes, and whether the editor should
offer it is the open question of `docs/specs/visual-editor-edits.md` §8.3b. Only the ops written in
this document count as present. An `INHERITED` op of a preset that the body invokes (below) does
not, so the seed-setting ops are still offered beside an inherited one.
Whether they should be is an open question for the team.

The op node itself is not set as a whole. The container is set, with a literal or with `reset`. The
payload items are edited by `visual-editor-edits.md` §8.3a: set, add, remove and move, and for a map
payload, entries added, removed and renamed.

#### Presets in a rule body

A preset's body can invoke a preset (`presets-spec.md` §14 and §17.5, a bundle from a bundle). The
model reads such an invocation as the config reads one:

- A record value headed by a preset's name has `presetApplied`.
- An activation written by the name of an extension-headed preset is that extension's node. It is
  `ACTIVE`, with `presetApplied`. A written property that the scope declares is never such an
  activation.

The code does not meet the last rule today. It reads a written property whose name is also a live
extension-headed preset as that extension's activation as well (the `TODO` at
`EditorModelBuilder.build`).

Both offer `presets` as they do in a config, without the enclosing preset's own name, which would be
a 1-cycle.

The bundle's leaves not written in the body show `INHERITED` from the preset under the
reference, such as `(project preset 'big')`. These are the only `INHERITED` nodes in a rule body.
The model reads them from these sources:

- for a value reference, from the rule's display tree;
- for an activation reference and for a head refinement, from the preset's own layer, since the
  display tree has no activation and no base.

A container that the preset contributes shows as `INHERITED` op nodes, with their items (`append  op
INHERITED  (project preset 'tagged')`). They are the ops of the preset's contribution, in the order
and with the seed-setting op that the fold takes. The code does not meet this today in two cases. A
map's `sort` is left out (the `TODO` at `ContributionLiterals.ops`). The cell of a refined preset
holds several contribution points, which the code joins lowest priority first, with the
seed-setting op of the lowest point (the `TODO`s at the two `ContributionLiterals.contributionOf`).
A nested record shows its leaves. The only exception is a nested record contributed inside a map
value. It is `INHERITED` with no value, and `clearPreset` refuses to write it.

A head can have a chain of refinements through this document's presets that comes back to the rule
(`a: b {}`, `b: a {}`). Its problem is then the composer's cycle warning at its key, and not
"unknown target".

### 8.4 Dump

```text
defaults: [default]  SET_HERE  (config)  {slot}
  [0] "Quick builds"  rule app → root App "Application"  SET_HERE  (config)
    port: Int  SET_HERE  = 9090  (config)
    res: Res  NOT_SET
    tags: [String]  SET_HERE  (config)
      append  op  SET_HERE
        [0]: String  SET_HERE  = "p"  (config)
    +fast "Fast mode"  extension Fast  AVAILABLE
  [1]  rule nope → ?  SET_HERE  (config)
    ! unknown target 'nope' in a defaults rule
presets: [String: default]  SET_HERE  (config)  {slot}
  ["quicker"]  preset quick → root App via 'quick' "Application"  SET_HERE  (config)
heads defaults: app root "Application", fast extension "Fast mode", Res record, Named trait "Named things"
heads presets: app root "Application", fast extension "Fast mode", Res record, quick preset
```

A slot's line ends in `{slot}`. A rule's line has these parts:

1. `<name> "<rule's display name>"`;
2. `rule` or `preset`, then `<head> → <kind> <qname>`;
3. ` via '<preset>'` for a refined preset head;
4. the head's display name in quotes.

A head that does not resolve reads `→ ?`, and its problem is a diagnostic line. An op's line is
`<op>  op`. After the tree, there is one line `heads <slot id>: <spelling> <kind> "<display name>",
…` for each slot, before the `roots:` line. The goldens are in
`editor-scenarios/rules-and-presets.yaml`.

### 8.5 Diagnostics and inputs

`EditorModelBuilder.build` takes the registry, the document and its evaluation, and five optional
inputs, whose doc comment says what each gives: the schema index, `defaultsErrors`, `presets`,
`defaultsWarnings` (§11) and `classRefs` (§5.1). Two of them carry the rules and the presets of this
section:

- `defaultsErrors`: the errors of the defaults composition for this document. These are the
  rule-head and rule-body diagnostics. The evaluation of the document does not report them, since
  the evaluator drops a rule that it cannot resolve.
- `presets`: the composed `PresetTable`. It gives the `PRESET` head choices and the target of a
  refined head.

The server passes all five. Without `defaultsErrors`, no node holds an error of the composition,
such as an error in a rule body. The `problem` of a head that does not resolve is then the message
of the head's resolution (`RuleHeadResolution`), or the composer's warning at the key of a preset
when `defaultsWarnings` holds one. Without `presets`, the model offers no preset choices.

The playground's `editorModel` (`:playground`) passes the index and `presets`, and none of the other
three. Its model then holds no error or warning of the defaults composition, which its `validate`
reports. Whether the playground should pass them, as the server does, is an open question for the
team.

## 9. Presets

This section is the read side of using presets from the editor, at the three invocation positions of
`presets-spec.md` §6.2. The edits are in `visual-editor-edits.md` §9. The builder takes the preset
table (`PresetTable`, the composed table that the document is evaluated against) as an input with
the index. Without it, the model offers no presets. Every field below is additive.

```text
EditorModel(…, rootPresets)      // the root-headed presets: root choices of their own
Node(…,
  presets,       // the presets that apply at this node: PresetChoice(name, displayName?, summary?,
                 //   head, headKind)
  presetApplied?,// the preset that this node's written value invokes (`res fast {}`, `fast {}`)
  invokedPreset?,// the preset that a value invokes where presetApplied cannot say so, as a choice
)
PresetChoice(name, displayName?, summary?, head, headKind)
                 // head: the target's name as it is written in a config (a root's or an
                 //   extension's block name, a record's type name); headKind: ROOT | EXTENSION | RECORD
```

The target of a preset is the scope that its head resolves to. A preset whose head names another
preset (`docs/specs/presets-spec.md` §17.3) has the target of that preset. With `fast: app { … }`
and `faster: fast { … }`, both are root presets with the head `app`.

The presets apply at these positions:

| position | node | presets |
|---|---|---|
| value | a `PROPERTY` whose declared type is a record, or a union with record branches | the record-headed presets whose head is that record, or one of the union's record branches |
| activation | an `EXTENSION` that is `AVAILABLE`, that is `ACTIVE` because its activation is written in this document (plainly or by a preset), or that is `ACTIVE` by a default | the extension-headed presets whose head is that extension, except the preset that activates it |
| root | the model (`rootPresets`) | the root-headed presets, the current one included. There are none in a document with a quotation slot (`presets [ … ]` or `defaults [ … ]`) written at its root, which is a settings host or a plugin descriptor. The head of such a document resolves against roots only, by the bootstrap-ordering restriction of `presets-spec.md` §6.2. A root that only declares such a slot and leaves it unwritten takes a root preset as any other root does |

The lists come from `PresetItems` (`:xdl-lsp-core`), the lookups that completion uses at the three
positions. The editor and completion therefore offer the same presets. The lists hold only live
entries, since a poisoned or shadowed name is never offered (`presets-spec.md` §5.1). They are
filtered by the identity of the head at each position, and are in table order. Visibility needs no
filter, since the table is the closure that the document can invoke (`presets-spec.md` §15.1).

Design decisions:

- An activation's presets are on the extension, not once on the block. A client lists them under the
  extension that they activate ("Hot reload: activate, or apply preset fast"). The double-activation
  rule (`presets-spec.md` §6.2) is then a fact about one node. An extension that a preset's bundle
  activates in this body, and that is not written in this document, has no presets. A second activation
  in that body would collide with the bundle's. An extension that a default activates keeps its
  list. The activation of a default is not an activation in this body, so `<preset> {}` evaluates.
  The preset's layer then takes precedence over the default's, except where the default's layer is
  above the invoking document's, such as an init-layer default under a project script
  (`presets-spec.md` §6.3). An extension that this document activates keeps its list, so that the
  client can replace the activation with a preset. The replacement activates nothing twice.
- The root presets are a list of their own (`rootPresets`), and not entries of `roots`. A root
  choice is a schema root, and `switchRoot` takes only those. A preset switches the root through
  `applyPreset` (`visual-editor-edits.md` §9).
- Value presets are on properties only. A list element or map entry takes no preset. A `[K: Union]`
  entry is not an invocation position (`presets-spec.md` §11). An element of a record list would
  need the container edits of `visual-editor-edits.md` §7, which do not apply presets.

`presetApplied` is set when the written head names a live preset of the table that the node resolved
to:

- on the `ROOT`, when the top-level head is a root-headed preset that is not a schema name;
- on a `PROPERTY`, when its written value is `<preset> { … }` with a record-headed preset whose head
  is the value's record. No union branch may have that name, since schema names come first;
- on an `EXTENSION`, when `<preset> { … }` is written in the body for an extension-headed preset
  whose head is that extension. Such an extension node's `written` is the invocation, so
  `deactivate` deletes it as it deletes a plain activation.

`invokedPreset` names the preset that a value invokes where `presetApplied` cannot, as the choice
that a picker shows. It is read-only: the value is not this document's invocation, so no preset op
acts on it, and `clearPreset` refuses it (`visual-editor-edits.md` §9). The two fields are never set
together. It is set:

- on an `INHERITED` `PROPERTY` whose value is written, where it is defined, as a record-headed
  preset's name. A build file that applies `hotAndOften`, whose definition writes
  `thermals hot { allowExceedingBy 2 }`, shows `thermals` invoking `hot`. The value's provenance gives
  the document and the span of the assignment that defines it, and the model reads the head written
  there: `hot`, or `veryHot` for `thermals veryHot {}` where `veryHot` refines `hot`. It reads the
  value's leaves for none of this, so the name holds when the definition overrides every leaf that
  the preset gives. The assignment is read in the rules of the contributions that the preset table
  was composed from, which the caller passes (`presetSources`), when the definition is in one of
  their documents, and otherwise in this document's own text. Without the contributions of another
  document, as for a plugin's own descriptor, whose declared plugins' descriptors the server does
  not keep, a value defined there names no preset. A value inherited in a preset's body (§8.3) is
  read the same way;
- on a list element or map entry, and on an op payload item in a rule body, written as a preset's
  name. These are not invocation positions of `presetApplied` (see the decisions above). A payload
  item that the language refuses there names none.

An extension that a preset activates names it in `activatedBy` (§6), so `invokedPreset` is never set
on an extension.

The `displayName` and `summary` come from the preset's own `///` docs, the doc of the
definition-site anchor (`presets-spec.md` §13). They are split by the heading rule of §3.

The dump (§7) prints these fields:

- `  applies '<name>'` on the line of a node with `presetApplied`, after its source;
- `  invokes '<name>'` on the line of a node with `invokedPreset`, at the same place;
- a node's presets as an indented line `  presets: <name> "<display name>", …` after its summary;
- the model's root presets as a last line `root presets: <name> "<display name>", …`.

On the wire (`EditorModelJson`, §3), a choice is `{"name", "displayName"?, "summary"?, "head",
"headKind"}`, under a node's `presets` and under the model's `rootPresets`. `presetApplied` is a
string. `activatedByPreset` is an array of one choice (§6), and so is `invokedPreset`.

## 10. Available extensions show their schema

An `AVAILABLE` extension node has children too, so that a client can show what the extension would
add before it is activated. The builder builds them as it builds an active extension's children:
from the extension scope's declared properties and its applicable extensions. Nothing is written
there, and there is no effective value:

- A property is `INHERITED` with its schema default (the source `SCHEMA_DEFAULT`), else `NOT_SET`
  when optional, else `MISSING`. Only schema defaults count. A user default or a preset that would
  apply when the extension is active is not shown. Its cell is keyed by the activation's path, which
  does not exist yet. A record property has no value, so it has no children
  (`visual-editor-edits.md` §7.6). No node there has diagnostics or presets.
- An extension that applies inside it is an `AVAILABLE` node with no children. An extension that
  targets an extension, or itself, can nest without end, so the model shows one level.
- The ids are the ones that the nodes have when the extension is active (`outer.level`), so a client
  keeps its selection across the activation.

The nodes are read-only. The planner refuses every op on a node under an `AVAILABLE` extension, also
on an extension shown under it: "activate 'outer' to edit 'outer.level'". `activate` on the
available extension itself makes them editable. The check of `visual-editor-edits.md` §4 is not
affected, because the children are inside the subtree of the extension that is activated, whose rows
can change.

The goldens are in `editor-scenarios/available-extensions.yaml` and
`edit-scenarios/available-extensions.yaml`.

## 11. Warnings

`Node.warnings` holds the W-class warnings that the toolchain already reports, apart from
`diagnostics` (the errors), so that a client can tell the two apart. It is additive. The model
computes no warning of its own. Its inputs are these:

- the evaluation's `EvaluationResult.warnings`, such as `W-COMPOSE-NONEMPTY-EMPTY-SEED`;
- the warnings of the defaults composition located in this document, on the document's own rules,
  such as `W-DEFAULT-REDUNDANT`, `W-COMPOSE-NOOP-REMOVE`, `W-COMPOSE-NOOP-SORT`,
  `W-COMPOSE-ORDER-CONFLICT`, `W-DEFAULT-CONFLICT` and `W-PRESET-INTERPOSITION`. These are the
  `defaultsWarnings`, which the server filters by document, as it filters `defaultsErrors`.

An error is on every node whose written range holds it, except the root and an extension outside a
rule body, which hold none (§3). A warning is on one node only: the innermost node whose `written`
range holds the warning's range. A client then marks the row that shows what the warning is about,
such as a rule body's property or an op, and not each of its ancestors. Only what is written in this
document has a `written` range, so a warning is never on a contributed row. A warning that no node
holds is on the root. Whether an error that no node holds should be on the root too is the open
question of §3.

The dump prints a warning as an indented `? <message>` line after the node's `!` lines. The goldens
are in `editor-scenarios/warnings.yaml`.

## 12. Asking again: `xdl/editorModelChanged`

A client asks for a document's model (`xdl.editorModel`) again after its own edit to the document.
The model can also change with no such edit, because the builder builds it from the document's
universe and from the defaults and presets that reach it. The server therefore sends a notification
when the model can have changed:

```
method: xdl/editorModelChanged
params: { "uri": "<document uri>" }
```

- When: the server evaluated an open `.xdl` document again with no edit to it, and committed that
  evaluation. One cause is a universe rebuild, after a schema is edited in an editor or on disk, or
  after a new manifest from a Gradle sync. Another is a manifest commit that changes the document's
  universe or moves it to another. Another cause is an edit of a defaults host or a plugin
  descriptor whose defaults or presets reach the document. After the commit of such an evaluation,
  `Coordinator.commitEvalOutcome` calls the server extensions (`ServerExtension.onReevaluated`), at
  the point where it may also ask the client to pull its inlay hints again. The editor's extension
  (`:xdl-lsp-editor`, §2) then sends the notification.
- After the commit: a model that the client asks for in response is built from the state at its
  request. That state is the one the evaluation committed, or that of a later evaluation.
- Never: for the document's own edits, which the client knows of; for a closed document; or for an
  evaluation that a newer one replaced. The newer one sends its own notification, or is an edit of
  the document.
- Opt-in: only a server with `:xdl-lsp-editor` sends it, and only to a client that sets
  `initializationOptions.editorModelChanged: true`. Such a server announces the feature
  `editorModelChanged` (§2), and a client that finds no such feature in the announcement refreshes
  its model on its own edits only. The client must handle the method (in LSP4J, a
  `@JsonNotification("xdl/editorModelChanged")` on its client class). The client sends no reply, and
  the server waits for nothing.

A series of rebuilds can send several notifications for one document. A client merges them into one
request.

## 13. Unset records show their schema

A `PROPERTY` whose declared type is a record, and that is not written in this document, has children
too. Its state is `NOT_SET`, or `MISSING` when it is required. The children let a client show what
the record holds before it is added, as for an `AVAILABLE` extension (§10). The builder builds them
as it builds a written record's children: from the record's declared properties and its applicable
extensions. Nothing is written there, and there is no effective value:

- A property is `INHERITED` with its schema default (the source `SCHEMA_DEFAULT`), else `NOT_SET`
  when optional, else `MISSING`. Only schema defaults count, as in §10. A user default or a preset
  that would fill the record when it exists is keyed by a path that does not exist yet. The view
  therefore shows less than adding the record gives. No node there has diagnostics or presets. The
  `C-MISSING-PROPERTY` for the record itself stays on the record's row.
- Depth guard: the view is one level deep. This is a requirement. A record property shown under an
  unset record has no children. An extension shown there is an `AVAILABLE` node with no children
  either. A record property under an available extension (§10) has no children too. A
  record can contain its own type (`record Res { next: Res? }`), so a view with no limit would not
  end. A client must never see a truncated tree that it cannot tell from a complete one. The
  one-level rule therefore applies at every unwritten record, and is the complete rule. For example,
  an unset `next` under a written `res` shows its own level, with its own `next` closed.
- The ids are the ones that the nodes have when the record is added (`res.cpu`), so a client keeps
  its selection across the add.

The nodes are read-only. The planner refuses every op on a node under an unset record, also on an
extension or a nested record shown there: "add 'res' to edit 'res.cpu'". `add` on the record itself
makes them editable, as `activate` does for an extension. Presence stays a value of its own
(`visual-editor-edits.md` §7.6), since nothing under the view ever writes. A union-typed property
has no children until a branch is chosen. A client reads the view only from the model. Such a
property is the only `NOT_SET` or `MISSING` property with children, which is how a client tells it
(`ModelRows.isUnsetRecord` in `:xdl-editor-presentation`).

The goldens are in `editor-scenarios/unset-records.yaml` and `edit-scenarios/unset-records.yaml`.
