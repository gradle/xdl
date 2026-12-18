# Visual editor edits (spec)

This spec builds on `visual-editor-model.md`. These decisions shape it:

- The language server plans the edits, and the client applies them.
- The editor shows the effective items, and never the op records.
- An inherited list element can be removed, with a `remove` op.
- A property with no fallback can be removed too. Its error then shows in place.

## 1. Shape

```text
xdl.planEdit [uri, textSha, op]  →  { format, textSha, label, edits: [ {range, newText} ], select? }
```

The wire forms are those of `EditOpJson` in `:xdl-editor-model`, which holds their rules. The
server adds `format` and `textSha` to the plan that `EditOpJson` writes:

```json
op:     {"op": "set" | "override" | "reset" | "add" | "activate" | "deactivate"
               | "switchBranch" | "switchRoot"
               | "addElement" | "addEntry" | "removeElement" | "restoreElement"
               | "moveElement" | "own" | "renameKey"
               | "addRule" | "removeRule" | "moveRule" | "addPreset" | "removePreset" | "setHead"
               | "applyPreset" | "clearPreset"
               | "addOp" | "removeOp" | "moveOp",
         "node": "<node id>",            // switchRoot: "" (may be left out)
         "literal": "<.xdl text>",       // set; addElement, addEntry, switchBranch, optional (§6, §7)
         "branch": "<branch label>",     // switchBranch (§6); addElement, addEntry, optional (§7)
         "root": "<root spelling>",      // switchRoot only (§6); a root's declared type name is accepted too
         "key": "<.xdl key text>",       // addEntry, addPreset; renameKey, the new key (§7, §8)
         "at": "start" | "end",          // addElement, addRule, optional (§7, §8)
         "index": 2,                     // moveElement, moveRule, moveOp; addElement, addRule, addOp, optional (§7, §8)
         "head": "<rule head>",          // addRule, addPreset, setHead (§8)
         "preset": "<preset name>",      // applyPreset only (§9)
         "opName": "<op name>",          // addOp only (§8.3b)
         "lineWidth": 120}               // optional: the client's line width in columns (§3)
answer: {"format": 3, "textSha": "<hex>", "label": "Set Java version",
         "edits": [{"range": [start, end], "newText": "..."}], "select": "<node id>",
         "dropped": ["<name>", ...],     // switchRoot, setHead and applyPreset, possibly empty; switchBranch and set when they drop (§2, §6, §8, §9)
         "added": ["<name>", ...],       // the same ops, by the same rule; switchBranch when it leaves required properties unwritten (§6, §8, §9)
         "retyped": ["<name>", ...],     // of dropped, those the new root or branch declares with a type the value does not fit
         "addedLabels": ["<label>", ...]} // the display names of added, from the edited result's model, in its order
```

The op argument is a JSON string (what a client sends) or a JSON object. The optional fields are
read only when they are present. `EditOpJson.decode` reads the op, and its checks are the rules of a
malformed op. An op is malformed in these cases:

- `switchBranch` without `branch`, `switchRoot` without `root`, `applyPreset` without `preset`, and
  `addOp` without `opName`;
- `addEntry`, `addPreset` and `renameKey` without `key`;
- `addRule`, `addPreset` and `setHead` without `head`;
- `moveElement`, `moveRule` and `moveOp` without an integer `index`;
- `addElement` and `addRule` with both `at` and `index`.

It is also malformed when it is not a JSON object, or with a missing or unknown `op`, a missing
`node` on any op but `switchRoot`, a field of the wrong JSON type, an `index` that is not an integer,
an `at` other than `start` or `end`, or a `lineWidth` that is not a positive integer.

A failure completes the request exceptionally, through `ExportFailure`, as the exports do:

- `InvalidParams` for a missing argument or a malformed op;
- `ContentModified` for a `textSha` that is not current;
- `RequestFailed` with the planner's reason for a refused plan, such as an op on a document with no
  definition that is not empty (§6.2, "Root switch"), and for a document that is not an open
  configuration. A refused plan carries the `data` `"refused"`, so that a client can tell it from the
  other failures with that code.

The server advertises `xdl.planEdit`, but it is not one of `JSON_EXPORTS`. Those take one argument,
and are read-only views that a skill reads.

- `textSha` is the SHA-256 (lowercase hex, of the UTF-8 text) of the text that the client's model
  was built from. The server plans against its current text of the document, and refuses with
  `ContentModified` when the hash is different. The client then fetches the model again. The hash is
  of the content, not the LSP version, because LSP4IJ does not expose the version that it sent
  through a stable API. The answer repeats the hash.
- `edits` are half-open UTF-16 ranges `[start, end)` into that text, which do not overlap. The
  client applies them in reverse order inside one named command, so that one operation is one undo
  step. The command's name is `label`, the op's verb and the node's display name or name, such as
  "Set Java version".
- `select` is the id of the node to select after the refresh. The edit keeps the node's id.

`xdl.editorModel` has the same `textSha` field, so that a client knows which text a model describes.

Two more commands serve agents, through `xdl-lsp-client`'s `model --dump` and `edit` verbs:

```text
xdl.editorModelDump [uri, node?]          →  { format, textSha, dump }
xdl.planEdits [uri, textSha, ops, dryRun]  →  { format, written, textSha, resultSha?, label… | steps, edits, changed?, lost?, needs?, warnings?, checked? }
```

`dump` is the text form of the model (`EditorModelDump`), or of the subtree of `node`.
`xdl.planEdits` plans one op or an array of ops in order with `EditBatch` in `:xdl-editor-core`. Op
`k` is planned against the text that ops 1 to `k-1` produce. The batch is refused when an op is
refused, or when the result has an error that the text did not have. A required property that a
step leaves empty is the exception, and it is listed under `needs`. What a step drops or retypes is
kept in the result and listed under `lost`, with the value it held. An empty `textSha` plans
against the current text. The server never writes the file. The answer has the `edits`, and
`xdl-lsp-client` writes the file and keeps the old text for its `undo`. The batch, its answer and
the client verbs are `edit-planner-for-agents.md` §4.3.

The code does not meet two of these rules today:

- A loss on the root, after `switchRoot` or an `applyPreset` on `""`, has no value in `lost` (the
  `TODO` at `EditBatch.run`).
- A new element (`addElement`) or a record that `add` writes empty, with a required property unset,
  refuses the batch with the error about that property, which `needs` should list instead (the
  `TODO`s at `add` in `EditPlanner.kt` and at `ContainerEdits.addElement`).

A dropped record or extension shows at most its branch in `lost`, since the model gives it no
value. Whether `lost` should render something for it is an open question for the team
(`edit-planner-for-agents.md` §4.3).

## 2. Operations

| op | arguments | effect |
|---|---|---|
| `set` | `node`, `literal` | replace the written value of a property, element or entry. For a property not written in the document (`INHERITED`, `NOT_SET`, `MISSING`), insert `name <literal>` by the placement of §3. A client therefore sends one `set` whenever a field is edited |
| `override` | `node` | write the node's current (inherited) value into the file |
| `reset` | `node` | delete the written property. The inherited value or the schema default comes back, or the node becomes `MISSING` |
| `add` | `node` | write a `NOT_SET` or `MISSING` record, list or map property empty (`{}`, `[]`, `[:]`), and a plain `String` as `""`. A record's required properties stay `MISSING`. Any other scalar, a refined string and a union have no neutral value, and are refused. The value is the user's to give (`set`, or `switchBranch` with a `literal`) |
| `activate` / `deactivate` | `node` | write `name {}` (the formatter's empty block) for an available extension / delete an activation written in this document |

`set` takes `PROPERTY`, `ELEMENT` and `ENTRY` nodes, and an element or entry only when it is written
in this document. `override`, `reset` and `add` take `PROPERTY` nodes. `activate` and `deactivate`
take `EXTENSION` nodes.

`set` refuses a record-typed node, whose properties are set instead. `override` on an inherited record
writes only the record, as an empty block: `thermals Heating {}`, with the typed head of its branch
where an empty block does not pick the branch (§6.2), else `res {}`. When the definition of the value
invokes a preset (the model's `invokedPreset`, `visual-editor-model.md` §9), it writes that preset's
reference instead, `thermals hot {}`, so that the value still names the preset here. The definition
already applies the preset at this position, so the reference composes with it and what the
definition wrote over the preset's leaves stays (`presets-spec.md` §6.4): a build file applying
`hotAndOften`, whose definition writes `thermals hot { upToTemperature 50 }`, keeps
`upToTemperature 50` under `thermals hot {}`. The planner still writes the reference only where it
changes no value. It models the text with the reference and compares every node's value, branch,
presence and conflict with the current model, and writes the typed head or the plain block where
they differ, which no golden reaches. The record node is then
`SET_HERE`, and its leaves stay `INHERITED`: the override pins the record and its branch in this
document, not the values under it. The defaults and presets that gave those values keep giving them,
so a later change to one of them still reaches this document, and each leaf has its own Override.
Writing the block changes no value of the effective definition: `RecordOverrideEquivalenceSpec`
checks this over every inherited record in the editor and edit goldens, which hold records reached by
defaults rules, by a preset the document applies, by a preset that another preset references, nested
records, unions, records with an active extension, a list or a map, a leaf whose contributions conflict,
a required leaf that a default gives, and map entries. The one difference it found is the order of a
map's entries: an inherited entry written into a map literal that the document already writes is
placed after that literal's entries, as `set` on a leaf of it places it too (§7.3), so it moves within
the composed map. `override` writes any other value through `configSourceLiteral` in `:xdl-eval`, which
renders primitives, lists, maps and a composed container's survivors. `add` refuses an `INHERITED`
property. For a record, its reason names setting only the properties that the change needs, for a
list `addElement` and for a map `addEntry`, which keep what the property inherits. For any other
type it names `override` (the `Deliberate:` in `EditPlanner.add`). An insertion into an enclosing
block not written in the document writes that block too (§6.2).

The structure edits are in §6, and the container edits in §7. The refusals of `deactivate` are in
§2.1.

`literal` is the value as `.xdl` text, which the client produces from its control: a number, `true`,
`:symbol`, or a quoted string. The server checks the literal before planning. It must parse as one
value. Else the plan is refused ("'…' is not one value"), since the text would not parse as the
property's value.

A property then takes the value, whatever its type says of it. The file keeps what the user entered.
A value that the type rejects leaves the property `INVALID`, such as a value that fails a
refinement, or a type mismatch. Its row shows the evaluator's message from the document's own
diagnostics. The reason is that an invalid value in the file breaks nothing, while dropping the
user's text loses it. The client keeps a field from sending a character that its literal cannot
hold. A numeric field takes only digits, and one point in a decimal field. A symbol field takes the
characters of a symbol, and not its `:`, which the field does not show (`FieldInput` in
`:xdl-editor-presentation`).

The value of a list element or map entry, and a map key, are still evaluated against their type,
through `Evaluator.bodyEvaluator(registry).evaluateStandalone(value, type)`. The planner refuses a
rejected one with the evaluator's message. The model shows no node for a member that the effective
tree omits, so a rejected member would disappear from the editor.

A `set` on a union-typed node can replace a written value of another shape, such as a record block
or a non-empty list or map. The new literal does not show what it replaces. The answer then names
what is lost in `dropped`, as `switchBranch` does (§6.2):

- for a block, the written properties that the literal does not write again, by name;
- for a list or map, the whole written value, by its text, cut at 40 characters.

`dropped` is present only when it is non-empty. A scalar replaced by a scalar, or a list or map
replaced by a list or map, names nothing, as a scalar switch names nothing. A written scalar that a
record, list or map literal replaces names nothing either, where `switchBranch` names it by its
text (§6.2). Whether `set` should name it in `dropped` is an open question for the team. Without
`dropped`, a `set` of a record literal over a written record of a union would lose the properties
that the literal leaves out, with no report. The agents eval found such a loss when an agent changed
the branch of a list element that way (`docs/specs/edit-planner-eval.md` §10.1).

### 2.1 The refusals of `deactivate`

`deactivate` deletes the activation written in this document. When none is written in the document,
the planner refuses it:

- an extension that is not active: "'hot' is not active";
- an extension whose `activatedBy` names a preset (`docs/specs/visual-editor-model.md` §6). The
  reason names the preset, the document that defines it when the source has one, and how to
  deactivate the extension here: "'hot' is activated by preset 'deps'; to deactivate it here,
  change preset 'deps' in settings.xdl";
- any other active extension, which a default activates: "'hot' is activated by a default, not by
  this document".

When this document applies a root preset, the reason names it too, and offers to detach it first:
"'hot' is activated by preset 'deps' through root preset 'stack', which this document applies; to
deactivate it here, detach 'stack' at the top first, or change preset 'deps' in settings.xdl".
Once the root preset is detached (`clearPreset`, §9.1), the activation is this document's own text,
which `deactivate` deletes. The other way is to change the preset where it is defined. The clause
"through root preset" is left out when the preset that activates the extension is the root preset
itself.

When the activation is written in this document and a default or the applied root preset also
activates the extension, `deactivate` deletes this document's block, and the extension stays
`ACTIVE` (§4 and §8.3c).

## 3. Placement and shape

- Smallest span. `set` replaces only the range of the written value. Nothing else changes.
- Insert position. `override`, `add` and `activate` insert after the nearest written sibling that
  comes before the property in schema declaration order. When there is none, they insert before the
  nearest following sibling, else before the block's `}`. The indentation is that sibling's, or the
  brace line's indentation plus two spaces (the formatter's indent).
- Block shape. An empty block `{}` becomes a multi-line block. A non-empty single-line block stays
  single-line (`, name value` before the `}`) while the line fits the line width below. When the
  line would be longer, the planner rewrites the block with every property on a line of its own. The
  new property is then at its place in declaration order, and the `}` is on a line of its own at the
  brace line's indent.
- Line width. The op's `lineWidth` is the client's line width in columns, the IDE's right margin.
  When it is not sent, the width is 100, the formatter's canonical width. These rules apply to it:
  - What the planner adds inline stays on its line while the line fits. This includes a property in
    a one-line block or next to a sibling on the same line, and an item in a one-line list, map or
    op record.
  - Where the line would be longer than the width, the planner rewrites a one-line block or
    container with every item on a line of its own (§7.3). For a block, this is the formatter's
    multi-line form (`docs/specs/canonical-format.md` §3.1), which a later format keeps. The
    formatter itself never breaks a block by the width. An item next to a sibling then takes a line
    of its own.
  - A value replaced in a one-line block (`set`, `switchBranch` to a scalar) follows the same rule.
    Where the longer value would be longer than the width, the planner rewrites the block with one
    property on each line.
  - The same rule applies to a literal that becomes a one-line op record, to the one-line `{ reset [
    … ] }` of `own`, and to a one-line chain written through (`res { cpu 2 }`, §6.2).
- Deletion. `reset` and `deactivate` delete the property's line when the property is alone on it.
  They also delete its `///` doc run, and a trailing `//` comment on the same line. Otherwise they
  delete the assignment and one separator. The rule is `EditPlanner.deleteSpan`. Deleting the only
  item of a one-line block leaves the space between its braces (`app { }`), where its canonical
  form is `app {}` (`docs/specs/canonical-format.md` §3.3). Whether the planner should write
  `app {}` is an open question for the team.
- Literals. `set` writes the client's literal as sent (trimmed), after it is validated. The values
  that the server renders (`override`) go through `renderPrimitiveLiteral` and
  `configSourceLiteral`. These quote strings with `"`, escape `\` and the control characters, and
  write floats through `renderDouble` in `:xdl-text`.
- Comments. An insertion before a following sibling goes above that sibling's run of `//` and `///`
  comment lines, so that the comments stay with the item that they describe. An insertion after a
  preceding sibling goes at the end of its line, after a trailing `//` comment.

## 4. The check

Before the server returns a plan, it applies the plan to the text in memory. It parses and evaluates
the result under the same universe and defaults, and builds the result's model. It refuses the plan,
with the reason, unless all of these hold:

1. The result parses, and still has a definition.
2. Every node outside the target's subtree is unchanged: the same ids, each with the same kind,
   state, value and source. Ranges and diagnostics are not compared, since they move with the text.
3. The target is in the state that the operation promises.

The promises of the operations of §2:

- `set`: `SET_HERE` with the literal's value, or `INVALID` for a property whose type rejects the
  value (§2);
- `override`: `SET_HERE` with the value that it had;
- `reset`: `INHERITED`, `NOT_SET` or `MISSING`;
- `add`: `SET_HERE`, or `INVALID` for an empty record that does not have its required properties;
- `activate`: `ACTIVE`;
- `deactivate`: `AVAILABLE`, or `ACTIVE` when a default or the applied root preset also activates
  the extension. The check is that nothing of the activation is written after the edit.

The refusal reads "the planned edit to 'x' would also change 'y'", or names the state reached.

With this check, the rules of §3 can be extended safely: a placement bug gives a refused plan, and
not a corrupted file.

## 5. Tests

The goldens are in `lsp/xdl-editor-core/src/jvmTest/resources/edit-scenarios/*.yaml`, one file for
each topic. Each case gives a document and an op, and the text after the planned edits or the
refusal. Their format is in the doc comment of `EditPlanGoldenSpec`, which reads them.

- the expected text after the edits (`result`), with an optional `label` and the `dropped` and
  `added` names;
- the refusal (`refused`).

A case names the node selected afterwards in `select` when it is not the op's node. The cases of §6
are in `switch-branch.yaml`, `switch-root.yaml` and `chains.yaml`. The cases of §7 are in
`lists.yaml`, `insert-after.yaml`, `maps.yaml`, `rename-key.yaml` and `container-values.yaml`. The
cases of §8 are in `rules.yaml` and `presets.yaml`.

`PlannerInvariantsSpec` applies each operation that it reads a client as offering to every node of
every golden document. It asserts that each plan is a refusal, or edits that keep the promises of
§4. `EditPlacementSpec` checks where the planner puts an item and the text that it writes, with
comments around the items and at several line widths (§3 and §7.3). `PlanEditCommandSpec` and
`PlanEditsCommandSpec` in `:xdl-lsp-planner` test the commands, and `EditBatchSpec` in
`:xdl-editor-core` the batch.

The planner is in `:xdl-editor-core`, which is portable. The server command is a thin wrapper, as
`xdl.editorModel` is.

## 6. Structure edits

This section builds on §1 to §4: the same command, the same check, and the same refusal channel.

### 6.1 Model additions

- `Node.branch?`: for a node whose declared type is a union and that has a value, the label of the
  branch that the value resolved to. The label is in the vocabulary of `resolvedBranch()`: a
  record's simple name, a refinement's alias name as written, a primitive's kind name, or `[]` /
  `[:]`.
- `Control.Union(branches)`: one `Branch(label, displayName?, summary?, shape)` for each resolved
  branch, in resolved order. `shape` is `RECORD`, `SCALAR`, `LIST` or `MAP`. The display names and
  summaries come from the branch's own `///` docs (§3 of the model spec). Without them, they come
  from the docs of the referenced declaration. A client can then offer "Coordinates" rather than
  `Coords`.
- `EditorModel.roots`: the roots that a top-level body can switch to, as `RootChoice(rootName,
  spelling, displayName?, summary?)`. `rootName` is the root's block name. `spelling` is the head
  that resolves the root: the bare block name, or the qualified block name when the bare one is
  shared. A root with neither spelling is absent. `displayName` and `summary` come from the root's
  `///` docs.

`Branch` is `Control.Union.Branch`, and `shape` is the enum `BranchShape`. On the wire
(`EditorModelJson`, model spec §3):

- a branch is `{"label", "displayName"?, "summary"?, "shape": "RECORD" | "SCALAR" | "LIST" |
  "MAP"}`;
- a root choice is `{"rootName", "spelling", "displayName"?, "summary"?}`, under the model's
  `roots`.

A branch with `///` docs of its own uses only those docs, and none of the declaration's. `roots`
lists every root, the current one included, in the registry's order (block name, then qname). A
model with no definition has no roots, except the model of an empty document, which offers every
root that the document can start with (§6.2).

A `LIST` or `MAP` branch also has `control`: the branch's own `ListOf` or `MapOf` control. It is
omitted for the other shapes. A client edits the branch's items with it, since the node's own
control is the union.

A union node in its list or map branch is a container (model spec §6: `container: VALUE`, with its
elements or entries as children). It takes every container op of §7: `addElement`, `addEntry`,
`removeElement`, `moveElement`, `renameKey`, `own` and `reset`. The planner reads the branch's type
from the value, as the model does (`filledType`). In any other branch, or when the node is unset,
the planner refuses a container op, since the branch must be switched first: "'shape' is a union
whose value is its Int branch, not a list or a map; switch its branch first"
(`container-values.yaml`).

`branch` is set on properties, elements and entries, from the effective value's type, so an
inherited value names its branch too. A poisoned element or entry has no branch.

### 6.2 Operations

| op | arguments | effect |
|---|---|---|
| `set`, `override`, `add` | as §2 | as §2, and the enclosing block need not be written (below) |
| `switchBranch` | `node`, `branch` | replace the node's value with a value of `branch`, and reuse what fits (below). For an unwritten node, insert it as `set` does |
| `switchRoot` | `root` (a `RootChoice.spelling`) | replace the top-level head, and keep the properties that the new root declares with the same type (below) |

#### Writing through unwritten blocks

An insertion whose enclosing record or extension blocks are not written writes the missing chain,
from the innermost block out. Each block is placed in its parent by the rules of §3. For example,
`res.cpu` with no `res` written inserts `res { cpu 2 }`. The chain is single-line when it holds one
property and the line fits the line width, and multi-line otherwise, as the block-shape rule of §3
does. Writing an extension in the chain activates it.

`set`, `override`, `add`, `activate` and `switchBranch` write the chain. A record written through
holds only what the edit writes:

- Its `MISSING` required properties stay missing, for the user to fill in, since the planner never
  invents a value.
- Its inherited properties are not written, since they would become `SET_HERE`.

A block that holds one item that fits on one line is single-line. Inside a single-line block,
everything stays on one line.

The check of §4 (its item 2) treats each block of the chain as part of the edit. The block's own row
can change state, and new nodes can show under it. The nodes that existed under it must not change.

The chain goes through an inherited record and through an extension that a default activates. It
stops at a container, except at an inherited map entry whose value is a record, which it writes
through `put` (§7.6). The planner refuses a node under any other list element or map entry not
written in the document: "'boxes[0].size' is inside a list element or map entry this document does
not write". It also refuses a node under an unset record or an available extension, which are
read-only (model spec §10 and §13). A client writes such a record with `add`, or such an extension
with `activate`, first.

The presentation rules show the rows under every list element and map entry not written in the
document as read-only, the leaves of an inherited record entry included
(`ModelRows.insideUnwrittenMember` in `:xdl-editor-presentation`, `visual-editor-ux.md` §5). Whether
those leaves should be editable, as the planner allows, or read-only, is an open question for the
team.

#### Branch switch and reuse

The planner builds the new value from the node's current effective value:

| from, to | reuse |
|---|---|
| record to record | every property that the target branch declares with the same rendered type, written as its current literal. This is the written text when it is written in this document, so the comments inside a kept value survive. Else it is the `configSourceLiteral` |
| `Int` and `Float`, a refinement and its base, either way | the number, when the target accepts it |
| `String` and `Symbol`, either way | the text: to `Symbol` when it is a valid symbol, to `String` always |
| anything else | nothing |

The client's `literal`, when it sends one, is the new value of a branch that is not a record (§1).
Without a literal, the planner invents nothing for what it does not reuse:

- A record branch's other required properties stay `MISSING`.
- A list or map branch starts empty.
- A plain `String` branch takes `""`.
- Any other scalar branch that the old value cannot become takes its starting value, when the
  branch's rule accepts it: a set's first member, else `0`, `0.0`, `false`, `""` or `:name`. The
  switch is refused only when the rule accepts none of these.

Two rules meet here. The planner applies an action that the user started whenever it can, and does
not keep it pending. It also invents no value. Where the action needs a value, the planner writes
the starting value, and the client selects it in the field for the user to replace.

A `literal` sent with a switch to a record branch must be a value of that branch, or the switch is
refused. The planner then writes the kept properties, and not the literal. Ignoring a literal that
it has checked is a defect (the second `TODO` at `EditPlanner.Planning.switchBranch`). Whether a
record branch should take the literal, as an item of an op's payload does (§8.3a), or refuse it, is
an open question for the team.

A switch from one scalar to another names nothing in `dropped`. The field shows the new value, and
an undo brings the old value back, so there is nothing to confirm.

The value has a typed head (`Branch { … }`) only when another record branch of the union also
accepts its key set. This is `SchemaRegistry.recordBranchAcceptsKeys`, the `needsTypedHead` rule of
completion. The text is then what the author would write. The check of §4 asserts that the node
resolves to `branch`.

`switchBranch` takes a property, or an element or entry written in this document. The reuse works
in this way:

- A record value keeps, in the target's declaration order, each property that the target declares
  with the same `renderTypeName` as the current record. When the property is written here, the
  planner keeps its `name value` text verbatim. The comments inside the value survive, and the
  comments and `///` runs between the properties do not. Else the planner writes the effective value
  through `configSourceLiteral`, unless it is a schema default. A record has no literal, so an
  unwritten nested record is not kept. A written record value that several record branches accept
  has no effective record, so the switch keeps nothing of it. Whether it should keep the written
  properties that the target declares is an open question for the team.
- The typed-head test uses the key set that is written (kept), and not the required properties.
- A scalar is converted by the table. It is kept only when the evaluator's check accepts the result.
  A fractional `Float` to `Int`, a string that is not a symbol, and a number outside a refinement
  need a `literal`. A `Bool` is kept only as a `Bool`.
- The replacement keeps the old value's shape. It is single-line when the written value was, unless
  a kept text has several lines. A record of one kept property that fits on one line is single-line
  too, by the rule of a block written through (above), also when the old value was multi-line.
  Whether such a record should keep the multi-line shape is an open question for the team.

The promise is `SET_HERE` with the branch, or `INVALID` for a record branch without its required
properties.

An edit inside a union value can change which branch its keys select:

- The value is written in this document as an anonymous block, and the edit leaves keys that no
  longer select its branch. An example is a `reset` of the only key that the branch has. The planner
  then plans the same edit again with the branch written as the value's head (`place Address { }`).
  It answers that plan when the plan passes §4. The branch is then kept, and the removed key shows
  `MISSING`.
- The value is written in this document with a typed head, and after the edit the keys select only
  that branch. The planner then drops the head, when the plan without it passes §4. A head is
  written only where the keys are ambiguous.

The label is "Switch <node> to <branch>", by display names where the docs give them. `dropped` names
what the switch cannot carry over of what is written in the document, by its text. This is a written
record's properties that the new branch does not keep, or a written scalar, list or map that it
cannot reuse. An empty list or map is not named. `dropped` is present only when it is not empty,
and the client previews it as it does for a root switch.

For a record branch, `added` names the required properties without a default that the switch does
not carry over, and that it leaves unwritten. They read `MISSING`, or `NOT_SET` in a rule body,
where no node is `MISSING` (model spec §8.3). They are in declaration order, and `added` is present
only when it is not empty. The user must fill them in, and the client shows them with `dropped`. A
property kept from the old value is not in `added`, and neither are the optional and defaulted ones.
A scalar or container branch adds nothing. Whether a switch in a rule body should name its
properties in `added` is an open question for the team.

On an item of an op's payload (§8.3a), `switchBranch` names nothing in `dropped` or `added`, since
the item is replaced and an undo brings it back.

The refusals:

- "'size' has no branch 'Bool'; its branches are Int, Float";
- "'size' is already Int";
- "'count' is not a union";
- for an inherited element or entry, "'x' is not written in this document".

#### Root switch

The planner rewrites the head to `root`. The body keeps, verbatim, these assignments, and the
planner deletes the others by the deletion rule of §3:

- every top-level assignment whose property both roots declare with the same `renderTypeName`;
- every assignment that activates an extension (by identity) that applies to the new root.

Written assignments that match neither root are deleted too. A property that the new root declares
with another type is kept when that type accepts the value as written, such as a refinement whose
rule the value meets. Otherwise it is dropped, and also named in `retyped`, since its type is
incompatible. A branch switch does the same for each property.

The plan's answer has `dropped: [<names>]`, so that the client can show what goes before it applies
the plan. The plugin shows a popup with a compact unified diff and the removed and added lists, and
applies the plan on Apply or Enter. The check of §4 is relaxed: the result must evaluate to the new
root, and every kept property must keep its value and source. Kept extensions must stay `ACTIVE`.

The planner does not scaffold the new root's required properties. They show `MISSING`, as a `reset`
would leave them. `added` names the ones that are `MISSING` when the switch is evaluated, with the
defaults and the kept values counted. The client can then say which of them will need a value.

The planner merges each group of overlapping deletions into one, so that the plan's edits never
overlap. `dropped` lists the
deleted names in written order. It is present (possibly empty) on every `switchRoot` answer, and
absent on the answers of the operations of §2. `added` is present on the same answers, by the same
rule.

The label is "Switch to <display name or rootName>", and `select` is `""`. The refusals:

- for a spelling that is not in the model's `roots`: "unknown root 'nope'; the roots are app, lib,
  tool";
- "the document's root is already 'app'".

**Starting an empty document.** A document with no top-level body (blank, or only comments) has no
definition. Its model still offers `roots` and `rootPresets` (`visual-editor-model.md` §3), so that a
client can start it. In such a document, `switchRoot` to one of the `roots` and `applyPreset` on `""`
to one of the `rootPresets` write the document's first body, `<head> {}`. The head is the root's
spelling, or the preset's name. The body replaces a blank document. In a document that holds
comments, the body follows the comments after a blank line. The code does not meet this today for
comments that end in a blank line, which the body then follows after two blank lines or more (the
`TODO` at `EditPlanner.start`). The label is "Start with <display name or rootName>" (for a preset,
its display name or name). `select` is `""`, `dropped` is empty, and `added` names the properties
the root then misses, as for a switch. The check evaluates the result and requires its root to be the
root picked, with the preset applied when one was picked. The planner refuses any other op ("the
document is empty; start it with switchRoot or a root preset"). It also refuses an unknown root or
root preset ("unknown root preset 'nope'; the root presets are quick"). A document with no
definition that is not empty (several bodies, an unknown or shared block name) keeps the refusal
"the document has no definition to edit". Goldens: `edit-scenarios/start-empty.yaml`.

## 7. Containers

This section builds on §1 to §6: the same command, the same check, and the same refusal channel.
These decisions shape it:

- The editor shows the effective elements and entries. It never shows the op records that produce
  them (`seed`, `prepend`, `append`, `remove`, `reset`, `restrict`, `put`).
- The planner reads and writes those forms for the client. It writes the simplest text that gives
  the requested result.
- An inherited element can be removed, also when that leaves nothing.

The composition rules are in `composable-defaults-spec.md`. A list's effective value is `prepends ++
seed ++ appends`, without the elements that a `remove` drops. This document is the descriptor with
the highest priority:

- its own prepends come first, and its own appends last;
- its seed (a bare literal is a seed) replaces every lower seed;
- its `remove` reaches only what lower layers contribute;
- its `reset` floors every lower contribution.

A map's entries are the seed's entries and the `put`s', without the removed keys. A record value is
merged per leaf.

### 7.1 Model additions

There are three fields on `ELEMENT` and `ENTRY` nodes. They are all additive:

| field | on | meaning |
|---|---|---|
| `plane` | live list elements | `PREPEND`, `SEED` or `APPEND`: the op that placed the element (`CompositionOp`). Every element of a plain (not composed) list is `SEED` |
| `removable` | live elements and entries | `removeElement` applies (below) |
| `restorable` | `REMOVED` elements and entries | a `remove` of this document dropped it, so `restoreElement` applies |

The `state` tells an own item from an inherited one. A live element or entry is *own* when it is
`SET_HERE`: it is written in this document, or the key of an entry whose record merges several
contributions is written in this document. It is *inherited* when it is `INHERITED`. A client
applies these rules:

- Moves. An own element can move to index `j` only when the live element now at `j` is own too and
  has the same `plane`. The fold keeps the elements of one document's plane together: its prepends
  first, its seed in the middle, its appends last. The legal targets are therefore one run.
  Inherited elements keep their fold position. Map entries are not moved.
- Own this. `own` is offered when the container has a source that is not `CONFIG`. By §6 of the
  model spec, `CONFIG` means that everything the container shows comes from this document already.
  Any inherited element, removed element or merged inherited leaf makes the source `COMPOSED` or
  inherited.
- Drop own content. The inverse of `own` is `reset` on the container property. It deletes everything
  written in this document for the container, and the node is inherited again (§2).

`removable` is a field and not a rule, because of these exceptions:

- An inherited list element is not removable when another inherited element has the same value,
  since a `remove` names a value and would drop both.
- An inherited list element is not removable when its value has no literal form.
- A `CONFLICT` entry is not removable, since the planner does not resolve conflicts.
- Nothing under a list element or map entry not written in this document is removable or
  restorable, since editing it would require writing that element first.

The model dump (model spec §7) prints these facts last on the line, in braces: `{seed removable}`,
`{append}`, `{restorable}`.

### 7.2 Operations

| op | arguments | effect |
|---|---|---|
| `addElement` | `node` (a list), `literal`?, `branch`?, `at`? or `index`? | add one element at the end of the list (`at: "end"`, the default), at the start (`"start"`), or right after the live element at `index` (§7.3). The value is `literal`. Without it, the value is an empty record, list or map, else a scalar's starting value (`""`, a set's first member, `:name`, `0`, `0.0`, `false`). For a union element, the value is of `branch`'s type, and a `branch` is required. The op is refused only for a scalar whose rule accepts none of these values |
| `addEntry` | `node` (a map), `key`, `literal`?, `branch`? | add the entry `key: value`, with the value as for `addElement` |
| `removeElement` | `node` (an element or entry) | an own one: delete its text; an inherited one: write a `remove` for it |
| `restoreElement` | `node` (a `REMOVED` element or entry) | delete the value from this document's `remove` |
| `moveElement` | `node` (an own element), `index` | move it to the live index `index` (the rule of §7.1) |
| `renameKey` | `node` (an own entry), `key` | replace the entry's key text with `key`. Its value text and comments stay as written |
| `own` | `node` (a list or map) | write `reset [<the current live content>]`. The effective value does not change, and every later edit is local |
| `set` | an `INHERITED` entry, `literal` | write the entry with the new value, through `put` when necessary |
| `override` | an `INHERITED` entry | the same, with its current value; a record value as an empty block, its leaves staying inherited (§2) |
| `reset` | an own entry that shadows an inherited one | delete its text, so that the inherited value comes back |

`literal` and `key` are validated as `set` validates (§2), against the element, value or key type.
`select` names the node to select afterwards:

- the new element or entry, for `addElement`, `addEntry` and `moveElement`;
- the entry under its new key, for `renameKey`;
- for `removeElement`, the next live element or entry, which takes the removed one's place, else
  the container (`EditPlanner.afterRemove`);
- the container, for `restoreElement` and `own`.

### 7.3 Text the planner writes

The container's written value is one of these: nothing, a literal (`[…]`), or an op record (`{ …
}`).

An empty op record (`name {}`) is not a value. The evaluator rejects it and drops the property, so
the model shows no inherited element under it. An add writes its op into the empty op record, as
`name { append [v] }`, `name { prepend [v] }` or `name { put [k: v] }`. The check of §7.4 then
compares the result against the model of the text without the empty op record.

#### Adding an element

This table is for an element at the end. An element at the start is the mirror, with `prepend` and
the first position.

| written | inherited content | text |
|---|---|---|
| nothing | none | `name [v]`, inserted by §3 and §6.2 |
| nothing | some | `name { append [v] }` |
| literal | no inherited `APPEND` element | `v` at the end of the literal |
| literal | an inherited `APPEND` element | the literal becomes `{ seed […], append [v] }` |
| op record | not relevant | at the end of its `append` payload. When there is none and no inherited element is `APPEND`, at the end of its `seed`, `reset` or `restrict` payload. Else a new `append [v]` op |

"Inherited content" is a live or removed child that is not own. Adding to a list that inherits
elements keeps them, with an append and not a seed.

#### Adding an element after another

`index` counts live indices, as `moveElement` counts them. The new element goes right after the live
element `t` at `index` when the document controls that position. Else it goes at the nearest
position on the same side of the seed that the document controls:

| `t` | the new element | is at |
|---|---|---|
| own | in `t`'s plane, right after `t` in the literal or op payload that `t` is written in | `index + 1` |
| inherited, and the next live element is own | in that element's plane, right before it in its payload | `index + 1` |
| an inherited `PREPEND`, and neither row above applies | after this document's last prepend, or as the first element by the start rule above when there is none | the count of own prepends |
| an inherited `SEED` or `APPEND`, and neither row above applies | before this document's first append, or by the end rule above when there is none | the live count minus the own appends |

The fold keeps the document's prepends first and its appends last. Nothing written can therefore go
between two inherited elements, and the last two rows are the nearest positions that the text can
give. An item goes into a payload by the layout of §3. It is on a line of its own, above the next
item's comment run, when the list is multi-line and its neighbor is alone on its line. Else it is
inline, with one separator.

#### Adding an entry, or writing an inherited entry

This applies to `addEntry`, `set`, `override`, and the chain of §6.2 through an inherited record
entry. The planner writes the entry in the first of these places that applies:

1. `name [k: v]`, when nothing is written and nothing is inherited;
2. `name { put [k: v] }`, when nothing is written;
3. at the end of a written literal;
4. at the end of the op record's `put` payload, then of its `seed`, `reset` or `restrict` payload;
5. a new `put [k: v]` op.

A key that already has a live entry is refused ("'env' already has the key "A"; set it instead"). So
is a removed key ("the key "A" of 'env' is removed; restore it instead").

#### A new key's text

This applies to a key that the planner writes anew: `addEntry`, `renameKey`, `addPreset`, and
`renameKey` on a preset. The key's value can be a String, of a `String` key type or of a refinement
over it. When its text is then an identifier (`[a-zA-Z_][a-zA-Z0-9_-]*`) other than `true` and
`false`, the planner writes the key bare. The evaluator reads such a key as that String. For
example, `"groovy-core"` is written `groovy-core`. Any other key is written as sent. The planner
never rewrites a key already written in the document, except the renamed key. The entry's id still
renders the key's value (`deps["groovy-core"]`), so the check and `select` are not affected. The
goldens are in `bare-keys.yaml`.

#### Removing

- An own element or entry: its item is deleted. When the item is alone on its line, the whole line
  is deleted, with its `///` run and a trailing `//` comment. Else the item and one separator are
  deleted.
- An emptied literal, or an emptied `seed`, `reset` or `restrict` payload, stays as `[]` or `[:]`,
  since an empty own seed is a value. An emptied `prepend`, `append` or `put` op is deleted. An op
  record left empty deletes the property.
- An own entry whose key a lower layer also contributes gets a `remove [k]` too, so that the entry
  goes and does not become inherited. This is an entry that overrides an inherited one, or whose
  record shows an inherited leaf.
- An inherited element or entry gets `remove [v]` (list) or `remove [k]` (map). The value is as
  `configSourceLiteral` writes it, and a record is `{ name value, … }` with its non-default leaves.
  The `remove` goes into the op record's `remove` payload or op. When nothing is written, the
  planner writes `name { remove [v] }`. A written literal becomes `{ seed […], remove [v] }`.

#### Restoring, moving and owning

- Restoring deletes the matching value from this document's `remove` payload, with the same emptying
  rules.
- Moving deletes the element's item and inserts it next to the element at `index`: before it when
  moving up, after it when moving down. When both items are alone on their lines, whole lines move.
  Else the item text moves, with one separator.
- Owning replaces the written value, or inserts the property, with `{ reset [ … ] }`. The payload
  has each own item's written text verbatim, and every other item's literal. It is on one line when
  the written value was, and the result fits in the line width (§3). Else it has one item on each
  line. The comments inside the kept texts survive, and the comments between the items do not.

A literal that becomes an op record keeps its text. For example, `tags ["a"]` becomes `tags { seed
["a"], append ["b"] }` on one line. It becomes the multi-line block when the literal has several
lines, or when the line would be longer than the width.

The planner edits a hand-written op record in place, whatever its op order. An op that the planner
adds goes at the end of the op record, and a `prepend` at its start. Several `prepend` or `append`
ops in one record accumulate, in source order. Moves and removals work across them.

### 7.4 The check

§4 applies, with the container as the edit's target. Every node outside the container's subtree must
be unchanged. The container's own row can change state and source.

Inside the container, the check compares the children by what they show, and not by id, since list
indices shift. It compares the kind, an entry's key, the state, value and branch, the source's kind,
layer and preset, the plane, and the subtrees. The promise of each op:

| op | after the edit |
|---|---|
| `addElement` | the live elements are the old ones, with one more own element that has the literal's value and branch. It is at the end, at the start, or at the index that the after-table of §7.3 gives. The removed ones are unchanged |
| `addEntry`, `set`/`override` on an entry | the entries are the old ones, with the key added (or replaced), own, with the value |
| `removeElement` | the live elements are the old ones without that one. For an inherited one, the removed ones have it added |
| `restoreElement` | the removed ones do not have it. The live ones are the old ones with it back, inherited, at the position that the fold gives |
| `moveElement` | the live elements are the old ones, with that one moved to `index` |
| `own` | the live elements show the same values in the same order, all own, with the source `CONFIG` and the plane `SEED`. Nothing is removed |
| `reset` on an entry | the entry is inherited |
| `renameKey` | the old key is gone. The new key holds an own entry that shows what the old one showed (value, branch, source, subtree). The other entries and the removed ones are unchanged |

A new scalar element without a `literal` takes its starting value. It is refused only when the
element type's rule accepts none ("a new item of 'tags' needs a value; send a literal"). A union
element without a `branch` is refused, since its branch is the user's choice.

### 7.5 Refusals

- A nested container not written in the document: "'m[0]' is a list element this document does
  not write". The structure ops of §6.2 give this refusal too. An inherited record list element
  cannot be edited in place. The client removes it and adds a new one.
- A container op on a union whose value is not in its list or map branch, as §6.1 says.
- `addElement` with `index`:
  - an index that names no live element: "'labels' has no element 2 to add after; its live elements
    are 0..1", or "…; it has no live elements";
  - a removed element as the node: "'tags[removed:0]' is a removed element; add to 'tags' with the
    index of a live element". A live index never names a removed element;
  - `at` and `index` together: "addElement takes 'at' or 'index', not both", also `InvalidParams` on
    the wire.
- `addEntry` with `index`: "'env' is a map; its entries have no order, so addEntry takes no index".
  An entry is added at the end of the payload that it goes into (§7.6).
- `renameKey`:
  - an inherited entry: "'env[\"A\"]' is inherited; only this document's entries can be renamed";
  - an own entry that overrides an inherited one: "… overrides an inherited entry; renaming it would
    bring the inherited one back". The model does not mark such an entry. The presentation rules
    therefore offer its key field for a rename that the planner refuses (`NodeEdits.keyEditable` in
    `:xdl-editor-presentation`). Which change to make is an open question for the team. One is a
    model field that marks such an entry, a change of the wire form, so that the key field offers no
    rename. The other is a rename by a `remove` and a `put` in the planner, which is not built
    (below, and §7.6);
  - a removed one: "… is removed; restore it before renaming it";
  - a blank key: "renameKey needs a new key for 'extra[\"k\"]'";
  - a key that the key type rejects: the evaluator's message;
  - the entry's own key: "'extra[\"k\"]' is already under the key \"k\"";
  - another live key: "'env' already has the key \"A\"";
  - a removed key: "'env' already has a removed entry under the key \"A\"; restore it instead".
- `moveElement` to an inherited element or across planes: "'tags[0]' can move only among this
  document's append elements, indices 2..3". To its own index: "'tags[2]' is already at 2".
- `removeElement` of an inherited duplicate: "'tags[1]' has the same value as 'tags[3]'; a remove
  drops both".
- `restoreElement` of a node that this document did not remove: "'tags[removed:0]' was removed by a
  default, not by this document".
- `own` of a container whose source is `CONFIG`, or that has no source: "'tags' shows only this
  document's content". `own` with a `CONFLICT` entry: "'pools[\"a\"]' has conflicting values; set it
  first". `own` is also refused with an item that has no literal form.
- `reset` on an own entry with nothing inherited under it: "'env["C"]' has no inherited value to go
  back to; remove it instead".

These are details of the rules above:

- The planner finds an own item's text by its written range in the literal or in any op's payload,
  several `append` ops included.
- A move between two items that are both alone on their lines moves whole lines, with the `//`
  comment lines above the moved item. Otherwise it moves the item text with one separator.
- An own entry that shadows an inherited one is removed from a written literal by deleting it inside
  the literal, and then converting the literal (`{ seed […], remove [k] }`). From an op record whose
  only op it empties, the `remove` replaces that op.
- A record's literal lists its leaves in declaration order.
- The removed children are compared as a multiset of key, value and source.
- `renameKey` replaces only the range of the written key. The key can be in a literal or in any map
  payload of the op record (`put`, `seed`, `reset`, `restrict`). The new key is the key as sent,
  trimmed and validated against the key type as `addEntry` validates it. It is spelled by the
  new-key rule of §7.3, and a key that needs quotes and escapes keeps them as sent. The new id
  renders the key's value.
- `renameKey` renames only an entry that is written in this document and that no lower layer
  contributes. Renaming an inherited entry, or an own one that overrides one, would take a `remove`
  of the old key and a `put` of the new key with the current value. This is not built.

The goldens are `lists.yaml`, `maps.yaml` and `container-values.yaml` under `edit-scenarios/`, and
`containers-edit-facts.yaml` under `editor-scenarios/` for §7.1. `-Dxdl.regen=true` rewrites the
model goldens in place.

### 7.6 Decisions

- Unset records are closed to edits. The planner does not let `set` expand an unset record and write
  it through the chain of §6.2, for two reasons. First, an optional record's presence is a value of
  its own (`x {}` is not the same as no `x`), so a field edit would switch presence without a sign.
  Second, a self-referential record needs a depth guard, which the client would see as a truncated
  tree. Both reasons are about writing. The model therefore shows an unset record's schema
  read-only, one level deep, with the depth guard that model spec §13 requires. The planner refuses
  every op under it with "add 'x' to edit 'x.y'". A client writes the record with `add` first
  (empty, with its required properties missing), and nothing under the view ever writes.
- Writing through an inherited map entry. The chain of §6.2 goes through an inherited entry whose
  value is a record. For example, setting `pools["main"].cpu` writes `pools { put ["main": { cpu 4
  }] }`, or writes into what is written in the document. The merge per leaf keeps the entry's
  other leaves. The chain still stops at an inherited list element, since a list element has no
  identity that a write could merge into.
- No new answer fields. `select` names the node to select. `dropped` and `added` are only on the ops
  of §6, §8 and §9. The export `format` stays 3, and the version of the feature `editPlanner` 1
  (`docs/specs/language-server.md` §7), since the op set and the model fields only grow.
- Not built: renaming an inherited entry's key, which takes a `remove` of the old key and a `put` of
  the new one with the current value. Moving map entries, and adding one at a position. Resolving a
  `CONFLICT` entry by `remove`, and `own` for one entry.
- Map order. The editor treats a map's order as the order in which the document mentions its keys,
  which is not the user's to choose: `addEntry` takes no index, and no op moves an entry or a
  preset (§8.4). This is against `docs/specs/map-ordering-spec.md` §1, where a map's entry order
  carries meaning, and a contributor chooses it by the order of a payload's keys or by `sort`.
  Whether the editor should place and move map entries is an open question for the team, as is
  whether it should offer `sort` (§8.3b).

## 8. Defaults and presets

This section builds on §1 to §7: the same command, the same check, and the same refusal channel. The
model side is `visual-editor-model.md` §8. These decisions shape it:

- The rule lists in settings documents and plugin descriptors are edited in place: rules are added,
  removed and reordered.
- The head picker offers every valid head: roots, extensions, records, traits and their
  intersections. At a preset head, it offers the concrete heads and the other preset names.
- A rule body is edited as the head's scope.
- The container ops in a rule body are shown as ops.

### 8.1 Operations

| op | arguments | effect |
|---|---|---|
| `addRule` | `node` (a `[default]` slot), `head`, `at`? or `index`? | add the rule `Head {}` at the end (`at: "end"`, the default), at the start (`"start"`), or right after the rule at `index` |
| `removeRule` | `node` (a `[default]` rule) | delete the rule |
| `moveRule` | `node` (a `[default]` rule), `index` | move it to `index` |
| `addPreset` | `node` (a `[String: default]` slot), `key`, `head` | add the entry `key: Head {}` |
| `removePreset` | `node` (a preset) | delete the entry |
| `renameKey` | `node` (a preset), `key` | rename the preset (the op of §7, for presets) |
| `setHead` | `node` (a rule or preset), `head` | rewrite the head, keep the body properties that the new scope declares with the same type, and delete the rest |
| `set`, `reset`, `add`, `activate`, `deactivate`, `switchBranch` | a node in a rule body | as §2 and §6, with the rule as the enclosing block |

`head` is the op's `head` field (§1), and `addRule`, `addPreset` and `setHead` require it. It is a
`HeadChoice.spelling`, or several trait spellings joined with ` & `. The planner resolves it as the
composer does (`RuleHeads`):

- It must name one declaration. For an intersection, each component must name one trait, and no
  component can repeat.
- A `[default]` head can be a root, extension, record, trait or intersection.
- A preset head can be a root, extension or record, or a live preset other than the rule's own name.

A new rule's body is empty. A rule holds only what is written in it, and the required properties are
the instance's business. `Head {}` is therefore always a valid rule. These are the text rules of the
rule ops:

- `addRule` and `addPreset` insert an item into the slot's list or map literal by the item layout of
  §7.3. The item is on a line of its own in a multi-line literal, inline with one separator in a
  one-line literal, and `[Head {}]` for an empty literal.
- An unwritten slot is written as `defaults [Head {}]` or `presets [key: Head {}]`, by the placement
  of §3.
- `removeRule` and `removePreset` delete the item by the removal rule of §7.3. An emptied literal
  stays `[]` or `[:]`.
- `moveRule` moves the item by the rule of `moveElement`. Whole lines move, with their comment run,
  when both items are alone on their lines.
- `renameKey` replaces only the key's text. A preset's key is spelled by the new-key rule of §7.3: a
  quoted name is written bare, unless it is `true` or `false`.

#### setHead

The planner replaces the head's range with `head`. It keeps each written body assignment verbatim
when the new scope declares a property of the same name and `renderTypeName`. For a root or
extension scope, it also keeps an assignment that activates an extension that applies to the new
scope. It deletes every other assignment by the deletion rule of §3. A `setHead` that drops every
assignment leaves `{}`. The answer has `dropped` (in written order) and an empty `added`, since the
body is kept and never scaffolded, as for `switchRoot`.

`select` is:

- the new rule, for `addRule` and `addPreset` (`defaults[2]`, `presets["fast"]`);
- the moved rule, for `moveRule`;
- the renamed preset, for `renameKey`;
- for `removeRule` and `removePreset`, the next rule, which takes the removed one's place, else the
  slot (`EditPlanner.afterRemove`);
- the rule, for `setHead`.

### 8.2 The check, and a rule's consequences

§4 applies, with two changes.

Inside the slot, the check compares the rules by what they show, and not by id, since indices shift.
It compares the head, target and problem, and the body's nodes by name, state, value and branch. The
promise of each op:

| op | after the edit |
|---|---|
| `addRule` | the rules are the old ones, with one more at the position asked, whose head is `head` and resolves |
| `removeRule`, `removePreset` | the old ones without that one |
| `moveRule` | the old ones with that one moved to `index` |
| `addPreset` | the old ones and the new key, whose head resolves |
| `renameKey` | the old key is gone, and the new key shows what the old one showed |
| `setHead` | the other rules are unchanged. This one has the new head, resolved, and each kept property has its value |
| body ops | the promise of §4 for the target node, and every other node of the slot is unchanged by id |

Outside the slot, a document that hosts rules for itself sees its own instance change when a rule
changes. Examples are a settings file, which is evaluated with its own defaults, and a project with
its own `defaults`. This change is the purpose of the edit, and not a side effect. The check
therefore accepts the consequences that a rule can have, and no other change:

1. Every edit is inside the slot's written assignment, or is the insertion of the unwritten slot.
   The rest of the text is unchanged, so the edited rules cause any other change.
2. A node outside the slot can change only in these cases:
   - before or after the edit, its source is a rule's (`USER_DEFAULT`, `PRESET` or `COMPOSED`);
   - it is an extension, since a rule activates extensions;
   - it is under such a node. A record that a rule makes present shows its leaves, and an extension
     that a rule activates shows its body.

   Take a node whose value is this document's own (`CONFIG`) or a schema default, before and after
   the edit. A change to it is refused as in §4, since no rule edit can cause it.

The planner checks item 1 on the plan, and item 2 on the models. A server can evaluate the edited
text under the defaults that it folded from the previous text, since the composition is per build
and not per keystroke. It then sees no change outside the slot, which item 2 accepts too.

### 8.3 Refusals

- A head that does not resolve, with the reason:
  - "unknown target 'nope' in a defaults rule";
  - "ambiguous head 'x': it names a.X, b.X";
  - "'Named' is a trait; a preset head names a root, an extension or a record";
  - "'Named & Named' repeats 'Named'; '&' is idempotent, so each trait may appear once";
  - "'A' in 'A & B' names no single trait";
  - "'A & B' is a trait intersection; a preset head names …".
- A head that is the preset's own name: "'me' cannot be its own head".
- A head that is not a name: "'a b' is not a rule head".
- `setHead` to the current head: "'defaults[0]' already has the head 'app'".
- `addPreset` and `renameKey` with a key that is not an identifier ("'a b' is not a preset name; a
  preset is named by an identifier"), or with a key that the slot already has ("'presets' already
  has the preset \"quick\"").
- An op on the wrong kind of node: "addRule applies to a [default] slot; 'port' is a property",
  "removeRule applies to a rule of a [default] slot; 'presets[\"quick\"]' is a preset".
- `addRule` after an index with no rule: "'defaults' has no rule 3 to add after; its rules are
  0..0".
- `moveRule` to its own index ("'defaults[1]' is already at 1"), or outside the rules.
- A slot written in a form that the editor does not edit (not a literal).
- `set`, `override` or `switchBranch` on a slot: "'defaults' holds rules; add them with addRule".
- A container op of §7 on a slot or in a rule body: "'defaults[0].tags' is in a rule body; its
  container is set or reset as a whole".
- `set`, `reset` or any op other than an item op on an op node: "'defaults[0].tags{0}' is a
  container op of a rule; add to it, or set or reset 'defaults[0].tags' as a whole". What is nested
  under a payload item, such as a record element's properties, is a rule body of its own. It takes
  the rule-body edits `set`, `reset`, `add` and `activate`, so that a record branch with a required
  property can be completed from its row. The model gives a list or map nested there the `OPS`
  shape and its `ops` (model spec §6 and §8.3), and the planner plans `addOp` on it. Whether such a
  container should be edited through its ops, or `addOp` refused there, is an open question for the
  team.
- A plan that edits outside the slot (§8.2, item 1): "the planned edit to 'defaults' reaches outside
  'defaults'".
- Any container op on a container that a lower layer's `restrict` seals (model spec §6,
  `restriction`): "'tags' is restricted by the settings default in settings.xdl: what this document
  adds to it is clipped; change the restriction there". The planner refuses it before planning. The
  fold would drop the addition, and the check would otherwise report only "would change its content"
  (`restricted.yaml`). Two ops are refused earlier, for another reason. `moveElement` of an
  inherited element is refused as inherited ("'locked[0]' is inherited; only this document's
  elements move"), and `renameKey` of an inherited entry likewise, or as a node that the model does
  not hold when the restriction clips the entry. Whether these two should give the reason of the
  restriction is an open question for the team.

The rule ops are `RuleEdits` in `:xdl-editor-core`, and the head resolution is `RuleHeadResolution`,
which the model uses too. The planner's own models take a rule's problem from its head only, since
the planner cannot fold the edited text's rules as its caller does. A body diagnostic that the
composer reports is therefore not part of the planner's check. The state promise of a body op still
holds. `add` on a rule-body record writes it empty, as it does everywhere. The server plans against
the preset table that the model was built with.

### 8.3a Container op payloads

A container written in a rule body shows as op nodes (model spec §8.3: `<property>{k}`, with a
literal as its only `seed`). Each op's payload is this document's text and nothing else, with no
fold and no inheritance. Its items are therefore edited by the item rules of §7.3, as text edits on
that literal (`PayloadEdits`):

- `set` on an item. Its literal is validated against the element, key or value type, as a container
  member's is, since the model shows no node for a member that the evaluator omits.
- `addElement` on the op node (at the end or at the start), or after an item (`index`).
- `removeElement`. The last item leaves `[]` or `[:]`.
- `moveElement`. An item on its own line moves with its comment lines.
- On a map payload, `addEntry` and `renameKey`. A key that the op already has is refused: "… already
  has the key "a"; set it instead".
- On a union-typed item, `switchBranch`. The item's text becomes the new branch's value: the literal
  given, else the branch's starting value, as for a new item of that branch. Nothing of the old
  value is reused, since a payload is written text with no fold behind it. The same branch, a branch
  that the union does not have, and a literal of another branch are refused, as at a property
  (§6.2).

A list op's payload takes no entry, and a map op's payload no element ("the op 'put' of
'defaults[0].env' is a map; add an entry instead").

An add on the rule-body container itself (the add control of its row) goes into its one op: its
literal, or the single op of an op record. When the container is unwritten, the add writes it as a
literal that holds the item (`tags ["q"]`, `env [A: ""]`). A container with several ops requires the
op to be named: "'defaults[0].tags' has several ops (append, remove); add to one of them".

The check is that of §8.2 (the edit stays inside the rule's slot), and the container check of §7.4
with the op node as the scope. The other items are unchanged, item for item. `set` and
`switchBranch` on an item, and the add that writes an unwritten container, take the promise check
of §4 instead (`PayloadEdits`). The plan selects the item written or moved. A removal selects the
next item, which takes the removed one's place, else the op node (`EditPlanner.afterRemove`). The
goldens are in `rules.yaml`.

### 8.3b Container ops as items

In a rule body, a container's ops are its items. They are added, removed and reordered as a list's
elements are, and each op's payload is edited by §8.3a. The ops are the evaluator's, except a
map's `sort`:

- a list takes `seed`, `prepend`, `append`, `remove`, `reset` and `restrict`;
- a map takes `seed`, `put`, `remove`, `reset` and `restrict`.

The evaluator also takes a map's `sort` (`docs/specs/map-ordering-spec.md` §1). The model does not
offer it, and `addOp` refuses it. Whether the editor should offer `sort` is an open question for
the team.

An op record can repeat an op, such as two `append`s. It takes at most one of the seed-setting ops
`seed`, `reset` and `restrict` (`composable-defaults-spec.md` §0). There is no other filter on what
is present. The model lists on the container the ops that it can take (`ops`, model spec §8.3),
which is what the client's picker offers.

| op | fields | effect |
|---|---|---|
| `addOp` | `node` (a list or map in a rule body), `opName`, `index`? | add the op with an empty payload after op `index`, else last. The payload is `[]`, and `[:]` for a map's op other than `remove`, which lists keys. A literal becomes an op record that keeps the literal as its `seed` (`{ seed ["p"], append [] }`). An unwritten container is written as the op record |
| `removeOp` | `node` (an op) | delete the op. The only op of a container takes the container's assignment with it, since an empty op record is not a value |
| `moveOp` | `node` (an op), `index` | move it to the op index `index` (the item move of §7.3: an op on its own line moves with its line) |

The refusals:

- an op that the type does not have: "'put' is not an op of 'defaults[0].tags'; its ops are seed,
  prepend, append, remove, reset, restrict";
- a second seed-setting op: "'…' cannot take 'restrict' now; it can take prepend, append, remove";
- `addOp` on anything other than a rule-body container;
- `removeOp` or `moveOp` on anything other than an op;
- `moveOp` to the op's own index, or outside the ops.

The check is that of §8.2, and that of §7.4 with the container as the scope. The ops after the edit
are the ops before it, with the op added, removed or moved. The plan selects the op added or moved.
`removeOp` selects the next op, which takes the removed one's place, else the container
(`EditPlanner.afterRemove`). When `removeOp` deletes a container that is the only item of a rule's
one-line body, the body keeps the space between its braces (`app { }`), by the deletion rule of §3.
The goldens are in `rules.yaml`.

### 8.3c Presets invoked inside a rule body

A preset's body can invoke another preset at a record value (`res big { … }`) or at an activation
(`turbo {}`), by `presets-spec.md` §14 and §17.5. The model shows both (model spec §8.3).

`applyPreset` on such a node plans as it does on a node of the config (§9). It writes or replaces
the reference head, or rewrites an activation's name. `clearPreset` writes the bundle's leaves as
the rule's own, as it does in the config, since the model shows them inherited under the reference
(model spec §8.3).

`clearPreset` writes a container that the preset contributes as this document's own ops. The
preset's ops are known (`ContributionLiterals`), for example `names { append ["n"], remove ["m"] }`,
or the literal `names ["n"]` for a lone seed. The code does not meet this today in two cases, which
show in the model too (`docs/specs/visual-editor-model.md` §8.3). A map's `sort` is left out (the
`TODO` at `ContributionLiterals.ops`). The cell of a refined preset holds several contribution
points, whose ops are joined in another order and with another seed-setting op than the fold's
(the `TODO`s at the two `ContributionLiterals.contributionOf`). Where the joined ops give another
value than the fold's, the check after the edit refuses `clearPreset`. The contribution is read in
one of two ways:

- In a rule body, a container is ops, and the planner reads the contribution from the rule's display
  tree.
- In the config, the planner reads it from the preset's layer, as the cell at the container's own
  scope. This applies when the root or a value is detached, and only into a container not written in
  the document. For example, `tagged {}` becomes `app { tags ["x"] }`, and `opped {}`
  becomes `app { tags { append ["o"], remove ["x"] } }` (`apply-presets.yaml`).

The ops move from the activation's rank to the document's rank. The check after the edit guards
this, and the planner refuses a fold that would reorder them against another layer's ops.
`clearPreset` refuses these cases:

- a container already written in the document over the contribution: "'tags' composes elements of
  preset 'tagged'; clearing it would take container ops". Merging the preset's ops into that text is
  not built;
- a nested record contributed leaf by leaf inside a map value: "… composes elements of preset
  'named'; clearing it would take container ops".

These rules apply in a rule body:

- `applyPreset` refuses the enclosing preset's name, which would be a 1-cycle: "'mine' is the preset
  being defined; a preset cannot invoke itself". The model does not offer it in the body.
- `setHead` and `addPreset` refuse a head whose chain of refinements through this document's presets
  comes back to the rule: "'c' would form a cycle: a → c → b → a".
- `setHead` keeps a reference activation that the new head's scope still has, as it keeps a plain
  one.
- `applyPreset` in a rule of a `[default]` slot is refused, since such a rule references no preset
  (`presets-spec.md` §14): "'defaults[0].thermals' is in a defaults rule; only a preset's body may
  name another preset". The model offers no presets there.

The body of a reference holds its overrides. A value that the referenced preset gives is `INHERITED`
under the reference. `set` and `override` on it write it into the reference's body, as in
`thermals hot { upToTemperature 35 }`. `reset` deletes it again, back to the bare reference.

`deactivate` on an extension that a default or the applied root preset also activates, for example
through a nested preset, deletes this document's block. The extension stays `ACTIVE` by that
activation. The check is that nothing of the activation is written after the edit, and not that the
extension is `AVAILABLE` (§4, `apply-presets.yaml`).

The goldens are `edit-scenarios/presets.yaml`, `edit-scenarios/preset-bodies.yaml` and
`editor-scenarios/rules-and-presets.yaml`.

### 8.4 Not built

`override` in a rule body outside a preset reference, where nothing is inherited; moving presets, by
the map order of §7.6; and a client-side intersection builder beyond joining `TRAIT` spellings.

## 9. Using presets

This section builds on §1 to §7: the same command, the same check, and the same refusal channel. The
model side (which presets apply where, and `presetApplied`) is `visual-editor-model.md` §9.

A preset is invoked by writing its name at a head position (`presets-spec.md` §6.2): the top-level
head, a record value's head, or an activation's name. The planner writes and replaces those heads.
The ops of this section never edit a preset's definition, which is the business of §8.

### 9.1 Operations

```json
op: {"op": "applyPreset", "node": "<node id>", "preset": "<preset name>"}
    {"op": "clearPreset", "node": "<node id>"}
```

`node` is `""` for the root, a `PROPERTY` for a value position, and an `EXTENSION` for an
activation. `applyPreset` without `preset` is malformed (`InvalidParams`). Every `applyPreset`
answer has `dropped` (possibly empty) and `added`. The preset supplies the values and nothing is
scaffolded, so `added` is empty at a value or an activation. On the root, `added` names the required
properties that are `MISSING` after the switch, as the answer of `switchRoot` does (§6.2). The
answer of `clearPreset` has neither.

| op | node | effect |
|---|---|---|
| `applyPreset` | `""` | rewrite the top-level head to the preset's name. Keep and drop the body by the rule of `switchRoot` (§6.2), against the preset's root. A preset of the current root keeps everything |
| `applyPreset` | a property | write `<preset> { … }` as the value (below) |
| `applyPreset` | an extension | write the activation as `<preset> {}`, or rename this document's activation to the preset |
| `clearPreset` | a node with `presetApplied` | replace the head with the plain one, and write the values that the preset gave as this document's own (below) |

#### Value position

When the written value is a block of the preset's record, the block stays as written, and only its
head changes. `res { cpu 2 }` becomes `res fast { cpu 2 }`, and `res Res { … }` or `res other { … }`
has its head replaced. The written properties are the overrides of the invocation. They are config,
and take precedence over the preset (`presets-spec.md` §6.3), so nothing is lost.

Any other written value is replaced by `<preset> { <kept> }`: a scalar, a list, or a block of
another union branch. `kept` are the written properties that the preset's record declares,
verbatim, with the same rendered type where the old value's record declares them too. The rest are
named in `dropped`. A written property of another type that the preset's record accepts is dropped,
where `switchBranch` and `switchRoot` keep it (§6.2). Whether `applyPreset` should keep it too is
an open question for the team.

With no written value, the planner inserts the property as `set` inserts it (§3, and the chain of
§6.2): `res fast {}`.

#### Activation position

An extension that this document activates, plainly or by another preset, has its written name
replaced by the preset's name. The body is the same extension's body, and stays. An unwritten
extension gets `<preset> {}`, placed as `activate` places the activation.

This includes an extension that a default activates. The double activation of presets-spec §6.2 is
two activations in one body, and the activation of a default is not written in that body. The
preset's layer then takes precedence over the default's, except where the default's layer is above
the invoking document's, such as an init-layer default under a project script (`presets-spec.md`
§6.3). A refusal of `applyPreset` here is wrong, since the hand-written `<preset> {}` evaluates
clean (`edit-planner-eval.md` §10.1).

#### Clearing

`clearPreset` makes an invocation a plain value that shows the same thing, as `override` writes an
inherited value. The preset's contributions become this document's. The head becomes the plain one:

- for the root, the root's spelling from `roots`;
- for an extension, its block name;
- for a property, no head (`{ … }`), or the record's name when another record branch of the union
  also accepts the key set (the typed-head rule of §6.2).

The planner finds what the preset contributed by evaluating the text with only the head replaced.
Every node of the subtree whose value or source changes is the preset's. The planner writes it with
its current value. A scalar is written as its literal, and a record as a block of its own contributed
leaves. An extension that the preset activated is written as its activation. The written items stay as written. The new
items go in by the placement of §3, several at one insertion point in declaration order. A record or
extension not written in the document is written whole.

`clearPreset` does not make the node empty. For that, `reset` deletes a property's invocation and
`deactivate` an activation's, as they delete any written value. The root cannot be empty.

### 9.2 The check

§4 applies, with the node as the target. The promises:

| op | after the edit |
|---|---|
| `applyPreset` on the root | the relaxed check of `switchRoot`, against the preset's root, and the root's `presetApplied` is the preset |
| `applyPreset` on a property | `SET_HERE` with `presetApplied` the preset, and every kept property keeps its value |
| `applyPreset` on an extension | `ACTIVE` with `presetApplied` the preset |
| `clearPreset` | no `presetApplied`. Every node of the subtree shows what it showed (kind, value, branch). A node whose source was a preset is `SET_HERE` with the source `CONFIG`, and every other node keeps its state and source |

The labels are "Apply preset <display name or name>" (with " to <node>" when the node is not the
root), and "Clear preset <name> from <node>" ("Clear preset <name>" on the root). `select` is the
node.

### 9.3 Refusals

- A preset that the node does not offer: "no preset 'nope' applies to 'res'; its presets are fast,
  big", or "…; it has none". A preset of the table that targets another head: "preset 'audit'
  targets extension hotReload, not 'res'", and for the root "…, not the document's root".
- A double activation, for an extension that a preset's bundle activates in this body and that this
  document does not write: "'hot' is activated by preset 'stack'; applying preset 'fast' would
  activate it twice".
- A node that already applies the preset: "'res' already applies preset 'fast'".
- `clearPreset` on a node with no preset: "'res' applies no preset". The container cases of §8.3c
  are refused too.
- `clearPreset` on a value that only inherits a preset, which the model names in `invokedPreset`
  (`visual-editor-model.md` §9): "'res' inherits preset 'big' and writes nothing to detach; clear it
  where the value is written".
- `applyPreset` or `clearPreset` on another kind of node: "applyPreset applies to the root, a
  property or an extension; 'tags[0]' is a list element".

### 9.4 Decisions and deferrals

- One op for three positions. `applyPreset` covers the root, a value and an activation, so a client
  offers "apply preset" in the same way at each. `switchRoot` and `activate` keep their meaning, a
  schema root and a plain activation. The root position uses the keep and drop rule of `switchRoot`,
  and its `dropped` answer.
- Overrides are kept. Applying a preset over a written value keeps what fits as overrides, because
  the preset is a layer under them, and not a replacement of them. A client that wants the preset's
  values without overrides resets the overrides afterwards.
- Clearing detaches. The other meaning, "back to nothing", is `reset` and `deactivate`. On the root,
  `switchRoot` to the preset's own root gives that meaning. It rewrites the head to the root's
  spelling and keeps the body, and the preset's values go. It is refused only when the root applies
  no preset and is already that root.
- Not built: presets at list elements and map entries (`visual-editor-model.md` §9), and the
  `clearPreset` cases that §8.3c refuses.

The goldens are `editor-scenarios/presets-in-pickers.yaml` for the model, and
`edit-scenarios/apply-presets.yaml` for the ops.
