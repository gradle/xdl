# The edit planner for agents (spec)

Status: implemented, with the deviations that §4.3 states, the open question of §4.3 and the parts
that §8 lists as proposed.

This spec says what the edit planner gives an agent that changes a `.xdl` file, and how the agent
reaches it: the server commands, the batch of ops, the verbs of `xdl-lsp-client`, their answers and
exit codes, and the flow of an agent around them. It builds on `visual-editor-model.md` (the model)
and `visual-editor-edits.md` (the ops, the check and the refusals), and uses their field and op
names. `edit-planner-eval.md` measures what the planner gives an agent, against direct edits of the
text. A part marked *(proposed)* is not built and is not API.

## 1. What the planner is

The edit planner (`EditPlanner` in `:xdl-editor-core`) takes one `.xdl` document and one requested
change. It answers either the text edits that make the change, or the reason why it does not make
it. Before it answers, it applies the edits in memory and evaluates the result under the same schemas,
defaults and presets. It refuses the plan if anything outside the target changed
(`visual-editor-edits.md` §4). The visual editor of the IntelliJ plugin uses it through the
language server, and the playground runs it in the browser. An agent reaches it through
`xdl-lsp-client` (§4).

## 2. The notions, one at a time

**The editor model**

`xdl.editorModel [uri, node?]` answers the document as a tree of nodes, or the subtree of `node`.
There is one node for each property, extension, list element and map entry of the effective value,
including those that the document does not write. Each node carries:

- its value;
- its state (`SET_HERE`, `INHERITED`, `NOT_SET`, `MISSING`, `CONFLICT`, `AVAILABLE`, `ACTIVE`,
  `REMOVED`, `INVALID`);
- its source, which is who gave the value (`CONFIG`, `SCHEMA_DEFAULT`, `USER_DEFAULT` with a `layer`,
  `PRESET`, `COMPOSED`) and where;
- its type, and the control that says what values fit (a `Choice` list, a `Union` with its branches,
  a `Number` with bounds);
- the presets and rule heads that apply there.

The model is specified in `visual-editor-model.md` §3.

**Node ids**

A node's `id` is its path, in the grammar that `xdl.contributionsJson` uses. It is `""` for the
root, then for example `port`, `res.cpu`, `tags[1]` and `env["APP_MODE"]`. A removed element is
`tags[removed:0]`. Ids are not opaque, so an agent can write one without reading the model. But list
indices are effective (post-fold) positions, which shift when elements are added or removed.

**Ops**

An op is one requested change, as JSON: `{"op": <kind>, "node": <id>, …}`. The kinds are those of
`EditOpKind` in `:xdl-editor-model`, and `visual-editor-edits.md` §1 gives each with its arguments
and the rules of a malformed op. Values are given as `.xdl` text in `literal` and `key`.

**The plan of one op**

`xdl.planEdit [uri, textSha, op]` answers the plan of one op: its `label`, its `edits` against the
text, the `select` of the node that the change produced or touched, and, for the ops that lose or
leave something, `dropped`, `retyped`, `added` and `addedLabels`. The fields, and which ops set
each, are `visual-editor-edits.md` §1. A refusal fails the request (`RequestFailed`) with the
planner's reason, for example `type mismatch: expected Int, got String` or
`'res' already applies preset 'fast'`.

**Staleness**

`textSha` is the SHA-256 of the UTF-8 text that a model was built from. The model carries it, and
the plan call sends it back. The server refuses with `ContentModified` ("the document changed since
its editor model was built") when its current text has another hash.

## 3. What the planner offers over hand-written text

Each example uses a golden case from `lsp/xdl-editor-core/src/jvmTest/resources/edit-scenarios/`.
The answers are those of `xdl.planEdit`, with the edit offsets left out, and the resulting text is
shown instead. The structured edit of §4.3 gives the same fields for each step, and one set of
`edits` for the whole batch.

### 3.1 It writes what the text does not show

From `lists.yaml`. The defaults of a plugin prepend `["first"]` to `tags` and append `["p", "q"]`.
The effective list is then `["first", "c", "p", "q"]`, though the file writes only `["c"]`:

```configuration
app {
  tags ["c"]
}
```

An agent asked to "drop `first` from tags" finds no `first` in the file. Through the planner, the
op is this:

```json
{"op": "removeElement", "node": "tags[0]"}
```

```json
{"format": 3, "textSha": "…", "label": "RemoveElement [0]", "edits": […], "select": "tags[0]"}
```

```configuration
app {
  tags { seed ["c"], remove ["first"] }
}
```

The same holds for these ops:

- `override`, which writes an inherited value into the file;
- `own`, which writes `reset [<current content>]`, so that later edits are local;
- `addEntry` on a map that inherits entries (`env { put [C: "3"] }`, `maps.yaml`);
- a `set` on a property whose enclosing blocks are not written, where the planner writes the chain
  (`chains.yaml`).

### 3.2 It refuses what would not evaluate

With `version: Version` and `type Version = Int where it in 8..25`, this op is refused:

```json
{"op": "set", "node": "version", "literal": "30"}
```

The reason is `value does not satisfy refinement 'Version': expected it in 8..25; did you mean
'25'?`. The message is the evaluator's, so the agent gets it before the file changes, and not from
a later `validate` run.

The refusal is the batch's (§4.3), and not the planner's. The planner writes a value that its type
rejects, and the editor shows the row `INVALID` (`visual-editor-edits.md` §2, and the golden "a
value failing the refinement is written and leaves the property invalid" of `set.yaml`). An agent
sees no row. So the batch refuses a step whose result has an error that the text did not have,
except a required property that a step leaves unset (§4.3, `needs`). The eval of the planner led to
this refusal (`edit-planner-eval.md` §10.1).

### 3.3 It says what a change loses

From `switch-branch.yaml`, with `type Place = Coords | Area | Address | String | [String]`:

```configuration
app {
  place {
    street "Main"
    label "home"
    meta {
      // keep me
      note "n"
    }
  }
}
```

```json
{"op": "switchBranch", "node": "place", "branch": "Coords"}
```

```json
{"format": 3, "textSha": "…", "label": "Switch Place to Coords", "edits": […], "select": "place",
 "dropped": ["street"], "added": ["lat", "lon"]}
```

```configuration
app {
  place Coords {
    label "home"
    meta {
      // keep me
      note "n"
    }
  }
}
```

`label` and `meta` stay, with their comment, because `Coords` declares them with the same type.
`street` goes. `lat` and `lon` are not written: `added` names them, and they need values. The
typed head `Coords` is written because `Address` would accept the same keys. A typed head is
written only when another record branch would. `switchRoot` adds `retyped`. In `switch-root.yaml`,
switching `app` to `lib` drops `port` and names it in `retyped`, because `Lib` declares
`port: String` and the file writes `port 8080`. The structured edit writes such a change, and its
answer names each loss in `lost`, with its old value except after a root switch today (§4.3).

### 3.4 It reads provenance

The model answers "where does this value come from" for each node. From
`editor-scenarios/defaults-and-presets.yaml`, in the dump form (`EditorModelDump`), which
`model --dump` prints:

```text
app  root App  ACTIVE
  port: Int  INHERITED  = 9090  (plugin default)
  debug: Bool  INHERITED  = false  (settings default)
  res: Res?  SET_HERE  (config)
    cpu: Int  SET_HERE  = 2  (config)
    memory: Int  INHERITED  = 1024  (plugin default)
  tags: [String]?  SET_HERE  (composed)
    [0]: String  SET_HERE  = "c"  (config)  {seed removable}
    [1]: String  INHERITED  = "p"  (plugin default)  {append removable}
roots: app, host
root presets: fast
```

A line starts with the node's name, indented under its parent's. The node's id is the names below
the root's, from the top down (`res.cpu`, `tags[1]`). `xdl-lsp-client effective` and `explain`
give values and contributions. On the same line, the model adds what an edit needs: the state,
whether an element can be removed, the plane of the element, and the branches and presets on offer.

### 3.5 What it does not offer

- `.xdls` schemas: the planner edits configurations only.
- A file that does not exist: the client reads the file first, and fails with `cannot read file`.
  An empty file, blank or only comments, is started with `switchRoot` or a root preset
  (`visual-editor-edits.md` §6.2, "Root switch"). A file with no definition that is not empty is
  refused ("the document has no definition to edit").
- Comments and `///` docs: no op writes them. Ops keep comments next to what they describe
  (`visual-editor-edits.md` §3). §6.2 of that spec records the gaps. Comments between properties do
  not survive a branch switch.
- Presets at list elements and map entries, and clearing a preset that composes container elements
  (`visual-editor-edits.md` §9.4).

## 4. How an agent reaches it

### 4.1 The commands

`:xdl-lsp-planner` serves the planner to clients of the language server, as
`PlannerServerExtension`, a server extension that the server finds with `ServiceLoader`. It answers
four commands (`PlannerCommands`, the authority for their names):

| command | answers | client verb |
|---|---|---|
| `xdl.editorModel [uri, node?]` | the model as JSON (`visual-editor-model.md` §3) | `model` |
| `xdl.editorModelDump [uri, node?]` | `{format, textSha, dump}`, the model in its dump form (§3.4) | `model --dump` |
| `xdl.planEdit [uri, textSha, op]` | the plan of one op (`visual-editor-edits.md` §1) | none; the IntelliJ plugin sends it |
| `xdl.planEdits [uri, textSha, ops, dryRun]` | the structured edit of §4.3 | `edit` |

The server never writes the file. `xdl-lsp-client` mirrors the names of the three commands that it
sends, since it depends on no module of the server.

### 4.2 The planner in the regular image

The regular `xdl-lsp` image carries `:xdl-lsp-planner` and the two modules it runs,
`:xdl-editor-core` and `:xdl-editor-model`. The visual editor's own part stays in `:xdl-lsp-editor`,
which the IntelliJ plugin and the tools of a Gradle distribution add: the `xdl/editorModelChanged`
notification. The class fields of the model are in `xdl-lsp-extension`, which only the tools of a
Gradle distribution add (`visual-editor-model.md` §2). `EditorFreePackageSpec` in `:xdl-lsp` asserts the boundary: the
image's `lib/` holds those three jars and no other part of the editor, and the server's own code and
runtime classpath hold none of it.

The reason is how agents start the server. The `SessionStart` hook of the skills boots the
`xdl-lsp --socket` on `PATH`, which is the regular image, so an agent reaches only what that image
carries. The two alternatives lost:

- a second image, with the extension's jars, installed in place of the regular one where agents
  run: two images to build, ship and choose between;
- leaving it to the user to add the jars to the server's classpath: an agent would have no planner
  unless its user had done so.

The cost is the size of the image: the three jars add about 460 KB, 8.4% of the rest of its `lib/`.

A server announces the planner as the feature `editPlanner` (`docs/specs/language-server.md` §7). The
client reads the announcement in the answer to `initialize`, and `model` and `edit` send no command
to a server that does not serve the planner at the version of the client. They fail with
`xdl-lsp has no edit planner` when the feature is absent, and with
`xdl-lsp edit planner version mismatch` for another version, both with exit 2, and the skills fall
back to editing the text. The client mirrors the name and the version of the feature as values
(`EDIT_PLANNER` and `EDIT_PLANNER_VERSION` in `Main.kt`), and `StructuredEditSpec` runs its verbs
against the image of `:xdl-lsp`.

### 4.3 The structured edit

The client has three verbs for it. Their command line is `USAGE` in `Main.kt` of `:xdl-lsp-client`,
and `lsp/xdl-lsp-client/README.md` documents each for its user:

```text
xdl-lsp-client model        [--root <dir>] [--dump] [--node <id>] <file>
xdl-lsp-client edit         [--root <dir>] [--dry-run] <file> [<textSha>] <ops-json | ->
xdl-lsp-client undo         [--root <dir>] <file> <resultSha>
```

`model` and `edit` open the file with its disk text, call the command and close it, as the export
verbs do. `model` prints the `xdl.editorModel` payload through the client's format gate. The full
model repeats the docs and controls of every node and can be large, so `--dump` prints the dump of
§3.4 instead, after a line `textSha <hash>`, and `--node` limits either to one subtree.

The client verb is `edit`, since it writes. The server command is `xdl.planEdits`, since the server
only plans, and the client writes.

**The batch**

`edit` sends one op or a JSON array of ops, and `-` reads them from standard input. `EditBatch` in
`:xdl-editor-core` plans them, and its doc comment holds the rules:

- Op *k* is planned against the text that ops 1 to *k−1* produce, and checked as a single op is
  (`visual-editor-edits.md` §4).
- All or nothing. A refused op refuses the batch, and nothing is written. In an array, the reason
  names the op: `op 3 (set place.lat): type mismatch: expected Float, got String`.
- The result must have no error that the text did not have, other than a required property that a
  step leaves unset (`needs`, below). Only the errors of the last text count, so a later op can set
  what an earlier switch leaves unset.
- **Back-references**: `"node": "$2"` is the `select` of op 2, and `"$2.version"` appends a path to
  it. One op can then fill the element that an earlier op added, whose id an agent cannot know in
  advance (§7).
- **Guard**: an optional `"expect": {"value": …, "state": …, "branch": …}` on an op refuses it when
  the node differs in the fields given. The node is read in the model that the op is planned against
  (§7).
- A refusal for a node inside a record that the file does not write names the `add` that makes it,
  since the model shows such a record's properties one level deep (`visual-editor-edits.md` §7.6).

An op that does not decode, a back-reference to an op that does not come before it, and an empty
array fail the request as invalid (`InvalidParams`), not as a refusal.

**Write first, report losses**

A step that drops or retypes something the file writes is written all the same, and the answer's
`lost` names each loss with the value it held (`street "Main"`). From that, the agent decides what
to do next (§5.1): say what was removed, fill a value back in, or undo and ask. The alternative was
to stop the write on a loss and ask for a second call that accepts it. That cost a second call on
every requested switch, the most common lossy edit, and named the losses without their values, which
the agent then had to fetch to ask about them (`edit-planner-eval.md` §10.2).

`undo <file> <resultSha>` puts back the text from before the `edit` that wrote `resultSha`, while
the file is still that text. The client keeps the old text beside its sockets, and nothing is sent
to the server.

**The `textSha`**

The `textSha` is optional. An agent that read the file with its own file tool has no hash, and a
mandatory hash cost a `model` call only to fetch it. Without it, the ops are planned against the
file as it is at call time. This cannot corrupt the text, since ops address nodes, and the `expect`
of an op guards a value that the agent acted on. With it (the first line of `model --dump`, or the
`resultSha` of the last answer), a file changed since is caught (exit 4). The check works across
processes: each call opens the file with its disk text, so an edit between `model` and `edit`, by
the user or by the agent's own text tool, is caught.

The client takes the argument of the shape of a hash (64 lowercase hex digits) as the `textSha`, before or
after the ops, and the options before or after the verb, since agents wrote all of these.

**Writing the file**

The server answers the batch's `edits` as one replacement of the planned-against text, with its
`textSha` and the `resultSha` of the result. The client reads the file again and writes it only
while its hash is still the `textSha` (else exit 4), and only when the edits give a text whose hash
is the `resultSha` (else exit 2). It then keeps the old text for `undo`, when it can save it, and
names each loss on standard error too, with the `undo` command that puts the file back.

**The answer**

The answer holds what a `validate` and an `effective` run would repeat, so a written edit needs
neither (§6). `EditBatch.encode` writes it:

- `written`, and the `textSha` of the planned-against text;
- for one op, the fields of its step at the top level, and for an array, a `steps` list. A step has
  the `label`, `dropped`, `retyped`, `added` and `addedLabels` of its plan (§2). A written step also
  has its `select`, and its `now`: the node's id, state, value and source after the change;
- `edits`, which the client prints for a dry run and leaves out once it has written the file, with
  the `textSha`;
- `lost` and `needs`, when they are non-empty;
- in a written answer, the `resultSha`, the `warnings` that the result adds, `changed` and
  `checked`.

`changed` is the lines written, before and after, so that an agent can tell its edit from an edit
that the user made meanwhile. `checked` is one sentence that says the result was evaluated. A small
model kept running `validate` and `effective` after a written edit until the answer said so
(`edit-planner-eval.md` §10.2).

**`lost`**

Each entry of `lost` is an entry of a step's `dropped` or `retyped`, followed by the value that its
node held before the step. An entry that names no node, such as the text of a dropped list, has no
value. The code does not meet this today for a loss on the root, after `switchRoot` or an
`applyPreset` on `""`, which shows no value (the `TODO` at `EditBatch.run`).

A dropped record or extension shows at most its branch, the branch only when the record is in a
union, since the model gives such a node no value. Whether `lost` should render something for a
record or an extension is an open question for the team.

**`needs`**

A required property that a step leaves unset is written unset, and the error about it is listed
under `needs`. Such a step is a switch to a record branch or a root, a preset on the root, a new
record element, or a record that `add` writes empty. An agent that has the values sets them in the
same batch (`added` names them in the step), and asks the user for the rest. The code does not meet
this today for a new element and for `add`, whose steps name nothing in `added`: the batch refuses
such a result with the missing property's error instead (the `TODO`s at `add` in `EditPlanner.kt`
and at `ContainerEdits.addElement`).

**Exit codes**

`edit` gives a refused plan and a failure of the tooling different exits, so that an agent tells
"change the op" from "the tool cannot help":

| exit | meaning | agent's next step |
|---|---|---|
| 0 | written, or planned with `--dry-run` | report each step's `label` and `now`; act on `lost` and `needs` (§5.1) |
| 3 | refused; the reason on standard error | change the op, or tell the user why it cannot be done |
| 4 | stale: the file is not the text that the `textSha` was taken of, or it changed while the server planned | read it again, rebuild the op |
| 2 | a failure of the tooling, an invalid op, or a server without the planner | fix the op; else fall back to text editing and `validate` |

Exit 4 is for a file that changed. The code does not meet this today: a server that stays busy with
earlier changes answers `ContentModified` too, and `edit` and `model` then exit 4 for a file that
did not change (the `TODO` at `Validator.exitFor` in `Main.kt` of `:xdl-lsp-client`). `undo` exits
4 when the file is no longer the edit's result, and 2 when no edit wrote that text.

### 4.4 An MCP server *(proposed)*

A Model Context Protocol (MCP) server could hold one connection to the warm socket server, and
expose two tools, `xdl_model(file, node?)` and `xdl_edit(file, textSha?, ops, dryRun?)`. The JSON
schema of an op would be generated from `EditOpKind` and the rules of `EditOpJson.decode`. With the
server, an agent gets typed arguments, and one connection for a series of edits. The server costs a
new process to install and to keep in step with the language server. The command-line verbs came
first: the skills already run `xdl-lsp-client`, the hook already boots the server, and the format
gate already covers a skew of versions. An MCP server can wrap the command line later, if the command
line proves too slow or too loose for typed tool calls.

## 5. Examples of the flow

### 5.1 Reporting a lossy edit

User: "make the place a coordinate at 52.5, 13.4".

1. `xdl-lsp-client edit app.xdl '<ops>'` with the switch and two `set` ops for `place.lat` and
   `place.lon`. The answer is exit 0, with `lost: ["street \"Main Street 1\""]` (§3.3).
2. A requested switch removes what the new branch cannot hold, so the reply of the agent says that
   `street` was removed, with its old value. This is one call.

Suppose the user had written "use coordinates for the place", and `place` also had a value that the
new branch would retype. The agent would then tell the user what changed and offer `undo`, or undo
and ask.

An `added` list without a `lost` is not a reason to ask, since nothing written is lost. The agent
fills the values in the same batch, or asks for the ones in `needs`. `lost` is a reason to ask,
unless the loss is what the request asks for. A requested switch removes the fields that the new
branch or root cannot hold, whether or not the user named them, and the agent reports them. These
are still reasons to ask, after `undo` or instead of it:

- a `retyped` value;
- a loss in a step the user did not ask for;
- a request that leaves the switch unclear.

The IntelliJ preview follows the same rule (`visual-editor-ux.md` §7).

### 5.2 A stale edit

The agent reads the model (`textSha` `9f2c…`), and then the user saves a change to `app.xdl`. The
edit fails:

```text
$ xdl-lsp-client edit app.xdl 9f2c… '{"op":"reset","node":"name"}'
xdl-lsp-client: the document changed since its editor model was built
$ echo $?
4
```

The agent runs `model` again and builds the op again from the new tree. It does not retry the old
op, since the node it named may now mean something else.

### 5.3 A skill step by step

For "set the Java version to 21", with the schema of `set.yaml` (`/// # Java version` on
`version: Version = 17`):

1. The id is a path that the agent can read off the file or the schema (`version`). When it cannot,
   `model --dump app.xdl` lists the node, with its display name "Java version".
2. `edit app.xdl '{"op":"set","node":"version","literal":"21"}'`.
3. On exit 0, report the label (`Set Java version`, the golden's) and the `now` of the step. On exit
   3, show the reason. It is the evaluator's reason, with its did-you-mean (§3.2 for `30`).
4. The structured edit needs no `validate` run, since the batch evaluated the result before it
   wrote it. Run `validate` when the agent also edited text by hand.

## 6. The skills

Both skills that write `.xdl` files, `xdl-authoring` and `xdl-gradle-authoring`, teach the
structured edit in step 5 of their `SKILL.md` and in their `reference/planner.md`. Their rules:

- **Which edits to make structured**: every change to an existing `.xdl` that ops express. These
  changes set, reset or override a value, add, remove, move or restore an element or entry, or
  activate an extension. They also switch a union branch or the root, apply or clear a preset, or
  add, remove, move or re-head a defaults rule or preset. The alternative was to make structured only
  the changes whose effect the text does not show: values inherited from or composed with defaults
  or presets (§3.1), lossy switches (§3.3), rules and presets, and changes of several steps. The eval
  measured the first rule and never ran the second (`edit-planner-eval.md` §10.2).
- **Several steps go in one batch**, with back-references for what earlier steps add (§4.3).
- **Edit text by hand** for new files, `.xdls` schemas, comments and docs, a restructure that no op
  expresses, and when `edit` exits 2. Then `validate`.
- **On `lost`**, report what the requested change cannot keep. For anything else, offer `undo`, or
  undo and ask (§5.1).
- **On `needs`**, ask for the values that the request did not give.
- **On exit 4**, read the model again. Never send again an op built from an old model.

`GalleryEndToEndSpec` in gradle/gradle's `xdl-skills` runs `edit` and `undo` against the shipped
client and server, and `evals/evals.json` of `xdl-gradle-authoring` has a case of a structured
edit.

## 7. Gaps and risks

- **Ids can move without a text change.** The text hash proves that the text is the same, but not
  that the model is. A universe rebuild or a changed defaults host can shift inherited elements, so
  `tags[1]` may name another element when the edit is planned. The IDE is told of this through
  `xdl/editorModelChanged`, and an agent on the command line is not. The `expect` guard of §4.3
  closes the gap: the agent sends the node's `value` and `state` as it read them. The alternative was
  a hash of the model beside `textSha`.
- **List indices.** Later ops name what earlier ops produced by back-reference (§4.3). Addressing an
  element by value (for example `tags[="p"]`) stays an option, if agents miscount list indices
  *(proposed)*.
- **No comment or doc ops.** An agent writes these by hand.
- **Refusal text is not a contract.** An agent branches on the exit code, not on the words of the
  reason. The reasons stay free to change.
- **Large editor models.** The full JSON repeats the docs on every node. `--dump` and `--node` keep
  it within a context window.

## 8. What is still proposed

- An MCP server over the command line (§4.4).
- Addressing a list element by value (§7).
