# The language server: request ordering and the evaluation cache (spec)

Status: normative, implemented, with the deviations that §3.2 and §6.5 state, and the open question
of §4.5.

This document specifies how the language server `xdl-lsp` orders the requests of a client against
its notifications, and which state each request reads. It covers the cache of the effective trees of
the open configurations, and the waits for an evaluation. It also covers what becomes of a schema of
the pool when its buffer closes, the commands that return JSON, and the announcement of the custom
features that the server extensions serve (§7). The features themselves, such as
completion and hover, are the doc comments of `:xdl-lsp-core` (`lsp/xdl-lsp-core/README.md`) and of
this module. The universes that a sync feeds the server are `docs/specs/multiverse-manifest.md`, and
the effective view is `docs/specs/effective-view.md`.

The document gives each rule with its reason, and the alternative it was chosen over where the
repository records one. Where a declaration of `:xdl-lsp` holds the details of a rule, the document
names it. Most of them are members of `Coordinator` and of `CoordinatorCaches`. Where the code does
not meet a rule today, the section says so and names the `TODO` that marks the work.

## 1. Terms

### 1.1 The writer

The writer is the one thread of the server that changes its state (`Coordinator`). It changes the
open documents (`DocumentStore`), the pool of schemas (`DocumentPool`) and the schema contexts with
their universes (`ContextSet`). It also keeps the schemas that discovery found, the closed schemas
waiting to leave the pool (§5), and the bookkeeping of the rebuilds. It dispatches every evaluation
of a configuration. Some of this state is confined to the writer, and the functions that read it
check that they run there (`Coordinator.checkOnWriter`).

A universe is built once and never changed (`Universe`, `docs/specs/schema-registry.md` §7.1). Any
thread reads one with no lock.

### 1.2 A task

A task is a unit of work that the writer runs, one at a time, in the order it was queued. Each
notification of the client that the server acts on queues one task, and the service that hands it in
does not wait for it. Timers and watches queue tasks too: a debounced rebuild, the eviction of a
closed schema, the follow-up of a rebuild (§3.6), a load of the manifests.

### 1.3 A generation

Each dispatch of an evaluation takes a generation, a number from one clock of the server
(`CoordinatorCaches.mintDispatchTicket`). The latest generation of a document is the generation of
its latest dispatch. An evaluation commits its result only while its generation is the latest one of
its document (§4.2).

### 1.4 The last good tree and the current tree

The cache holds, for an open configuration, the last effective tree that an evaluation of it
produced (`CachedEval`). That tree is the last good tree. It is current when the latest evaluation
committed for the document produced it, and when it is of the document's current version
(`CachedEval.isCurrentAt`). A last good tree that is not current is the tree of an older text, or of
the same text under a universe or defaults since replaced.

## 2. Threads

The server runs these threads and pools. Each is a field of `Coordinator`, whose doc comment gives
its details.

| Thread or pool | What runs on it |
|---|---|
| the writer (`writer`) | every change of the state, and the dispatch of the evaluations (§1.1) |
| the evaluation pool (`evalPool`) | the evaluations of the configurations, several at a time |
| the fan-out pool (`fanOutPool`) | the evaluations of the closed configurations that find-references and rename read |
| the tree readers (`treeReaders`) | a request that waits for the evaluation of the tree it reads (§3.3) |
| the timers | the debouncers, the refreshes of the client, the evictions of closed schemas |
| the thread of the connection | each request of the client, which LSP4J hands to the services |

The evaluation pool and the fan-out pool are work-stealing pools, with one worker per core and at
least two. An evaluation reads a registry that no thread changes after its build, so several run
against one registry at once (`docs/specs/schema-registry.md` §7.1).

The fan-out pool is apart from the evaluation pool for the reason at `Coordinator.fanOutPool`. A
request joins the tasks of its fan-out with no timeout. On the evaluation pool, it would wait for
the evaluations of a rebuild, and for a worker blocked on a publish to a full output.

While a request computes its answer, the writer may run tasks that no message of the connection
queued, such as a debounced rebuild or an eviction. A request therefore reads only structures that
are safe for that: a universe, read once per request so that a registry and an index come from one
build; the concurrent maps of `CoordinatorCaches` and of the document store; a snapshot of the pool
(`DocumentPool.parsedSchemas`).

## 3. Requests

### 3.1 The order of a connection

LSP4J hands the messages of a connection to the services one at a time, in the order the client sent
them. A notification queues its task on the writer and returns. A request waits until the writer has
run every task queued before it, and is then answered (`Coordinator.afterQueuedWork`). The answer is
therefore computed against the state that the notifications sent before the request leave: the text
of the latest `didOpen` or `didChange`, and the pool and the caches that the writer updated from it.
LSP4J reads no later message of the connection meanwhile, so no notification sent after the request
is applied before the answer.

The alternative that lost is a request that reads the state at once, with no wait. While the writer
is busy, such a request finds no document, or the text before the latest edit. A formatting request
would then return an edit computed on the old text, and the edit would corrupt the new one.

The wait is what the writer had queued. It is a few milliseconds as a rule, and up to about 200 ms
during the load of a workspace. The measurement is not recorded.

The services reach the coordinator through `CoordinatorGate` alone, so a request reads the writer's
state only from the `Answers` that a wait hands in. A read in a request method without a wait does
not compile. An `Answers` is never kept beyond the lambda it is handed to (see `Answers`).

### 3.2 How each request is answered

A request is answered in one of four ways.

After the queued work, on the thread of the connection (`Coordinator.afterQueuedWork`): completion,
hover, definition, the three requests of the type hierarchy, inlay hints, code lenses, code actions,
find-references, the preparation of a rename, rename, workspace symbols, the outline and the
semantic tokens of a schema, and every `workspace/executeCommand` command not listed below.

On the writer, after the queued work (`Coordinator.onWriterAfterQueuedWork`): the pull of
diagnostics (`textDocument/diagnostic`), the exports `xdl.effectiveJson` and `xdl.contributionsJson`
(§6.4), and every command of a server extension (`xdl.lsp.extension.ServerExtension`). These read
state that only the writer may read. The task of such a request runs after every task queued before
it and before every task queued after it. The request does not hop to the writer after the wait of
`afterQueuedWork`, which would queue its answer behind the follow-up of a rebuild that the wait let
in (§3.6).

From the text that the client last sent, with no wait (`SentText`): formatting, on-type formatting,
folding, and the outline and the semantic tokens of a configuration. These need nothing but the text
of a document, and are answered whatever the writer runs, a workspace load or a git command that
hangs included. The text is that of the latest `didOpen` or `didChange` sent before the request,
since the services write it on the thread that hands the notifications in, before the writer's task
is queued (`SentDocuments`). The answer is then as exact as one given after the wait. The outline
and the semantic tokens of a schema read its universe, and wait. Formatting and on-type formatting
decline a document that may not be edited (`DocClass.editable`). A read-only member of a universe
and a generated copy may not be edited, and the code does not meet the rule for them today. It
formats both (the `TODO`s of `DocClass.editable`).

With no wait and no state of the writer's: `initialize` and `shutdown`, the only requests of the
server itself (`XdlLanguageServer`). The server holds the coordinator itself, and these two read
none of its state. `RequestOrderingSpec` checks against the dispatch table of LSP4J that the server
takes no other request.

### 3.3 Requests that read the tree of a configuration

Code actions, inlay hints, code lenses and hover read the tree of the configuration they are asked
about, and so does completion where the text alone places the cursor in no block
(`Answers.completionReadsTree`). While the evaluation of the document's text is still running, such
a request waits for it on a tree reader, and the thread of the connection goes on reading messages,
keystrokes included (`Answers.afterCurrentEval`). When the document changed while the request
waited, the answer is empty, and the client asks again for the new text. When no evaluation is
running, the answer is computed at once.

Definition, find-references, the preparation of a rename, rename, `xdl.explainValue` and
`xdl.showEffectiveDefinition` wait for the evaluation of the cursor's document too (§4.6). They wait
on the thread of the connection, which reads no message meanwhile.

### 3.4 Time limits and failures

A wait for the writer lasts at most 30 seconds (`Coordinator.afterQueuedWork`). The request then
fails with `ContentModified`, which a client retries or drops, and is not answered from old text.
After the writer has shut down, at exit, a request fails with `InvalidRequest`, the answer of LSP
3.17 to a request after a shutdown. When the waiting thread is interrupted, the request fails with
`RequestCancelled`, and the thread stays interrupted. Each failure completes the request's future
and is not thrown, for the reason at `Coordinator.exportResult`. A request answered on the writer
fails with what its computation threw, an `Error` included (`Coordinator.onWriterAfterQueuedWork`).

A wait for an evaluation lasts at most 2 seconds for one request, however many trees it reads
(§4.6). It does not fail the request. When it runs out, the request reads the tree that the cache
holds then.

The deadlines are read on a monotonic clock, so a change of the system time moves none
(`Coordinator.monotonicMillis`).

### 3.5 A writer task never waits for a client's reply

A writer task never waits for the reply of the client to a request of the server, such as
`window/showMessageRequest` or `workspace/applyEdit`. The reply arrives on the connection, and the
connection reads no message while a request waits for the writer (§3.1). The writer and the
connection would then wait for each other, until the request fails after 30 seconds.

A request of the server is therefore sent and left to complete on its own. Rename asks whether to
apply a partial rename, and completes its answer when the reply comes
(`Coordinator.confirmPartialRename`). The binding of a reaction computes the edit of the chosen
descriptor on the writer when the reply comes, in a task of its own, and then asks the client to
apply it (`Coordinator.handleBindReaction`).

### 3.6 Rebuilds and their follow-up

An edit of an open schema rebuilds its contexts only when the edits pause for 100 ms
(`Coordinator.rebuildDebouncer`). Every other event that changes a schema rebuilds at once. A
request sent in the pause reads the universe from before the edits.

A rebuild queues its follow-up as a task of its own (`Coordinator.rebuildDirtyAndReevaluate`). The
follow-up evaluates again the open configurations of the rebuilt universes first, so that their
evaluations run on the pool while the rest runs. It then publishes the merged schema diagnostics,
asks the client for the semantic tokens of the open schemas again, and runs the eager pass (§3.7,
`Coordinator.followUpRebuilds`). Follow-ups queued before one runs are merged into it. A request
queued behind a rebuild reads the rebuilt universes and does not wait for the follow-up. Of what the
follow-up gives, a request reads only the tree of a configuration evaluated again, which it waits
for as for the evaluation of an edit (§4.6).

While a schema has changed since the rebuild, the follow-up publishes no schema diagnostics. A
schema's parse errors come from its current text, and its registry errors from the universe, which
is then one rebuild behind. The next rebuild publishes them.

### 3.7 The eager pass

With the initialization option `eagerDiagnostics`, a rebuild also evaluates the closed
configurations that each rebuilt context claims, so that their diagnostics show without an open
(`Coordinator.evaluateClosedConfigsOf`). No request reads their trees, so none is cached and no
request waits for one.

The pass keeps at most as many evaluations in flight as the evaluation pool runs at once
(`Coordinator.eagerInFlightLimit`). Each evaluation that ends queues the next fill, a writer task
that reads and prepares the next configurations (`Coordinator.runEagerRound`). An open
configuration's evaluation is then queued behind that many evaluations of the pass at most, and a
request waits for one fill at most. When one configuration cannot be prepared, the failure is logged
and the others are still dispatched (`Coordinator.dispatchEach`).

## 4. The evaluation cache

### 4.1 Dispatch

An open or an edit of a configuration dispatches its evaluation at once, with no debounce. The
writer reads the inputs of the evaluation, the home context, its universe and the composed defaults,
and takes a ticket of a generation (`Coordinator.dispatchXdlEval`). The evaluation then runs on the
evaluation pool, over the document and the inputs read at the dispatch. It reads nothing of the
writer's state, so the document and the registry agree while the writer goes on. When a later
dispatch has taken the place of an evaluation that has not started, the evaluation is skipped.

A reevaluation is the evaluation of a text that the user did not edit (§4.5). The follow-up of a
rebuild dispatches one for each open configuration of a rebuilt universe, for each whose home a
commit of the manifests changed, and for every open configuration after a load of the manifests
that changed no universe. An edit of a defaults host and a change of a plugin's descriptor dispatch
one too.

On the socket server, an open or an edit of a configuration dispatches no evaluation. The pull of
diagnostics that follows it evaluates the document (`ServerEnvironment.pullOwnsEvaluation`), on the
writer, and commits its tree under a generation of its own, with no publish
(`Coordinator.evaluateForPull`). An editor's pull commits nothing, since it may race with the
dispatched evaluation of an edit.

### 4.2 The commit gate

An evaluation commits under the lock of its document, and only while no later dispatch of the
document has started (`CoordinatorCaches.commitIfCurrent`). Two evaluations of one document then
commit one at a time, and the client's diagnostics and the cached tree come from one generation. An
evaluation that ends after a later one does not replace its result.

The generations come from one clock for the server, and not from a counter per document, for the
reason at `CoordinatorCaches.genClock`. A close removes the state of the document, and a counter of
the next open would start below the generations dispatched before the close.

A close removes the state of the document under the same lock, and the diagnostics are cleared after
(`CoordinatorCaches.onConfigClosed`). A commit that started before the close then ends before the
clear, and no publish follows it. A commit after the close stores and publishes nothing.

Inside the lock, the tree is stored before the diagnostics are published
(`Coordinator.commitEvalOutcome`). A client acts on a publish at once, with requests such as code
actions. Such a request waits for the evaluation only until the commit has stored its tree, so with
the publish first, it could find no tree or an older one.

### 4.3 What a commit stores

An evaluation that produces a tree, partial or not, stores it as the current tree, with the universe
it was evaluated against, its diagnostics and the document's version (`CachedEval`).

An evaluation that produces no tree keeps or drops the cached one by whether its state is transient
(`Coordinator.commitEvalOutcome`):

- A transient state keeps the last good tree, marked no longer current. It is a parse failure while
  the user types, an unknown or half renamed head, or several top-level bodies. It is also the same
  text after a change of schema or defaults under which it no longer evaluates.
- A text that parses with no top-level body, such as an emptied document, drops the tree. Such a
  text is stable, and each later evaluation of it gives no tree either (`effectiveCache` in
  `CoordinatorCaches.kt`).

The eager pass stores no tree (§3.7). A tree is also dropped at the close of its document, when its
file is withdrawn, and when a commit of the manifests removes its context or changes its home
(`CoordinatorCaches.onManifestCommit`).

A reader of a tree reads its universe (`CachedEval.universe`), and not the current one of its
context. A lookup keyed by identity, such as the extensions of a scope, finds none of the tree's
resolved types in another registry.

### 4.4 Which readers take which tree

These read only a current tree, since they place edits or chips at the offsets of the tree, or show
it:

- find-references, the preparation of a rename and rename, over the trees of the cursor's document
  and of every open configuration their fan-out covers;
- the quick fixes read from the tree, whose edits carry no version;
- inlay hints and the code lenses;
- `xdl.explainValue` and the effective view (`xdl.showEffectiveDefinition`);
- the catalog (`xdl.catalogJson`), for its universe, which is the universe of the current tree when
  there is one, else that of the document's home.

A tree of another text would place them at wrong offsets. A tree that the latest evaluation of the
same text no longer produces, as after a change of schema that made its head ambiguous, would show a
result that the document no longer has. Find-references and rename take their live path, on a clean
parse, when the tree is not current.

Hover, definition and completion read the last good tree, current or not. They then keep answering
while an edit leaves the text unparsed or its head unresolved, which is the transient state that
§4.3 keeps the tree for.

### 4.5 A reevaluation that the user did not cause

A reevaluation runs at the version that the cached tree carries, so the version alone does not show
that the tree is stale. The tree is therefore marked no longer current when the reevaluation is
dispatched (`CoordinatorCaches.supersedeForReevaluation`). The mark is set under the commit lock, so
an evaluation dispatched before, which commits already, cannot store its tree as current after it. A
reader that gives up its wait (§4.6) then never takes the tree of the old universe for the current
one.

After a reevaluation commits, the server asks the client for the inlay hints again, since nothing
else would make the client ask (`Coordinator.commitEvalOutcome`). The server extensions are told too
(`xdl.lsp.extension.ServerExtension`), for an open configuration whose result is published.

The refresh of the inlay hints is sent to a client that omits the capability
`workspace.inlayHint.refreshSupport` (`Coordinator.inlayRefreshSupported`). LSP 3.17 allows it only
to a client that advertises it, and the refresh of the semantic tokens follows that rule. No reason
for the default of the inlay hints is recorded. Whether to align the two is an open question.

### 4.6 The waits for the current evaluation

A request that reads the cache first waits for the evaluation of the text it was sent against,
against the current universe (`Coordinator.awaitCurrentEval`). The writer has run the tasks queued
before the request (§3.1), which hold the `didChange` that dispatched that evaluation, or the
rebuild whose follow-up dispatches it.

The server keeps, for each open configuration, the evaluation last dispatched
(`Coordinator.dispatchedEvals`). It is completed when its task has run, whether or not it stored a
tree, and when another takes its place. A wait follows each evaluation that takes the place of the
one it waits for, up to the latest. A rebuild gives each configuration that its follow-up evaluates
again an entry of its own, which the follow-up's dispatch takes over
(`Coordinator.awaitFollowUpEvals`). A request queued behind the rebuild then waits for the
evaluation against the rebuilt universe.

The waits of one request share one deadline, 2 seconds after the request starts to wait
(`Coordinator.awaitCurrentEvals`). Find-references and rename wait for the cursor's document and
then for each open configuration of their fan-out, within that one budget
(`Coordinator.assembleFanOut`), and the two lenses of a code lens request share one too. A
configuration edited just before the request is then neither missing from the references nor named
by rename as a document that does not evaluate. The preset sites of find-references and rename read
only the parse of the configurations, and wait for nothing.

A wait ends at an interrupt, and the thread stays interrupted. An evaluation of the eager pass has
no entry, so no request waits for it. On the socket server, an open or an edit dispatches nothing to
wait for (§4.1).

## 5. Closed schemas in the pool

### 5.1 Why a closed schema can stay

The pool holds every schema that a universe is built from: those that discovery found on disk, the
members that a manifest declares, and each open schema. The close of a schema's buffer clears none
of its diagnostics, since every rebuild publishes the merged diagnostics of every pooled schema and
withdraws those of a schema that left the pool (`Coordinator.onDidClose`). What the close changes is
the text of the schema's entry, and whether the entry stays.

### 5.2 At the close

`Coordinator.settleClosedSchema` settles the entry:

- The same file, still open under another URI, keeps that buffer's text.
- A schema that the workspace holds goes back to its disk text, so the open configurations that use
  it keep resolving. The workspace holds a schema that discovery found, one that a manifest context
  claims, and one that the scan of a root would find now (`Coordinator.discoveredOrClaimed`,
  `Coordinator.discoverableUnderScannedRoots`).
- In a session with no workspace folder, every schema goes back to its disk text, since there is no
  workspace to judge it against.
- A generated copy leaves the pool at once.
- Any other schema was pooled only because it was open. It goes back to its disk text at once, so an
  edit closed unsaved leaves every universe, and waits to leave the pool (`Coordinator.leavePool`).

Going back to the disk text rebuilds only when the text changed (`Coordinator.handBackToDisk`).

### 5.3 Leaving the pool

A schema waiting to leave the pool leaves it 30 seconds after its close, unless it is reopened,
discovered or claimed in between (`Coordinator.pendingEvictions`). It leaves at once when no file is
on disk. The delay serves the warm socket server, where each validation opens its schema and closes
it again. A validation repeated within the delay finds the pool entry and its universe as it left
them.

When the delay has passed, `Coordinator.evictClosedSchemas` judges the schema:

- A schema that the scan would find now is kept, as discovered.
- A schema in use by an open document of the fallback universe waits another delay
  (`Coordinator.schemasOpenDocumentsUse`). In use are the schemas that the trees of the open
  configurations reach, those that declare the roots their top-level heads name, the open schemas,
  and in turn every schema that these refer to.
- A schema of which git cannot tell, after a timeout or with a failing index, waits another delay
  too, and is not recorded as discovered.
- While an open configuration of the fallback universe is still being evaluated, every schema waits
  another delay, since that configuration has no tree yet to show what it uses.
- Every other schema leaves the pool.

A schema kept is read from disk again, since no event reports the edit or the deletion of a schema
outside the workspace. Only the fallback universe loses members this way, since a manifest universe
claims its members.

### 5.4 Settled again

The rule of §5.2 is applied again to every closed schema after a commit of the manifests that moves
the claims, and when a session with no workspace folder gets one
(`Coordinator.resettleClosedSchemas`). Either can remove the reason that kept a schema.

At each scan of a folder, when a session starts (`initialized`) and when a folder is added, the
schemas discovered there before and not found now are forgotten (`Coordinator.forgetUnfound`). A
closed one that a context claims goes back to its disk text, and any other leaves the pool. A warm
socket server runs no watcher, and this scan is its only news of a deletion. The schemas of a
removed folder are forgotten, except those that a remaining folder holds
(`Coordinator.removeFolder`).

At each load of the manifests, a closed schema that a context claims by its path alone, neither a
declared member nor discovered, is read from disk again, and leaves the pool when deleted
(`Coordinator.rereadSchemasClaimedByPath`). Such a schema, as one of an included build outside the
workspace folders, may have no event to report its change.

A watched-file event pools a new or changed schema, except one that a scanned root holds and its
scan skips, such as a packaged copy or a file that git ignores, unless it is pooled or claimed
already (`Coordinator.onDidChangeWatchedFiles`). A generated copy is pooled by neither an open, a
close nor an event.

## 6. The commands that return JSON

### 6.1 The exports

Four `workspace/executeCommand` commands return a JSON payload as a string, for a program to read
(`ExplainCommands.JSON_EXPORTS`). Each takes one string argument.

| Command | Argument | Payload | Computed |
|---|---|---|---|
| `xdl.effectiveJson` | the URI of an open `.xdl` | its effective tree (`EffectiveDefinitionJson`) | on the writer, by an evaluation (§6.4) |
| `xdl.contributionsJson` | the URI of an open `.xdl` | the contributions of the defaults to each property (`ContributionsJson`) | on the writer, by an evaluation (§6.4) |
| `xdl.catalogJson` | the URI of a document | the declarations of its universe (`CatalogJson`) | after the queued work, with no evaluation (§4.4) |
| `xdl.listScriptsJson` | the path of a build's root | `{format, scripts: [...]}`, the scripts of the root build (`Coordinator.handleListScriptsJson`) | after the queued work, from the manifests |

The shape of each payload is the doc comment of its serializer. The server advertises the four
commands in its capabilities (`Capabilities.BUILT_IN_COMMANDS`). The client `xdl-lsp-client` reads
them (`lsp/xdl-lsp-client/README.md`).

### 6.2 The format marker

Every payload is an object whose first field is `"format": N`, built by one function
(`xdl.lsp.json.exportObj`). The payload of a server extension's command carries the same marker
(`xdl.lsp.extension.ExtensionPayloads.export`). The field is first so that a reader can probe it as
a prefix of the text before it parses the payload. `xdl.listScriptsJson` returns an object and not a
bare array, since an array has no place for the marker.

N is `ExplainCommands.EXPORT_FORMAT`, 3 today. It versions the payloads of the four exports of
§6.1: it changes only at a change that breaks a reading of one of them, and never for an added
field. A reader accepts exactly this version. The rule, and why it differs from the version of the
universe files (`docs/specs/multiverse-manifest.md` §6), are the doc comment of
`ExplainCommands.EXPORT_FORMAT`. The repository records no list of the changes of each version.
What changed at version 3 is not recorded. `ExportFormatSpec` checks that every payload carries the
marker, and that every `*_JSON` constant of `ExplainCommands` is among the exports, the list that
the capabilities advertise.

N does not version the payload of a server extension's command, although that payload carries the
same marker. A change that breaks a reading of such a payload, such as the model of the visual
editor or a plan of the edit planner, raises the version of the extension's feature (§7.4) and
leaves N as it is, since a new N would turn away every client of every export. A new N still turns
away the payloads of the edit planner: `xdl-lsp-client` gates `model`, `model --dump` and `edit` on
N as well as on `editPlanner` (`emitExport` and `failOnSkew` in its `Main.kt`).

### 6.3 Failures

An export that has no answer fails the request, and returns no payload that holds an error
(`ExportFailure`). Two failures exist:

| Code | Message | When |
|---|---|---|
| `InvalidParams` | `missing document uri argument`, or `missing build root argument` | the argument is missing |
| `RequestFailed` | `no effective definition for this document` | the document is unknown or not a `.xdl`, or its evaluation gives no tree |

A failure has no `data`. A success then always carries a payload with its marker, and a reader that
got a payload got an answer, with no test of its keys. The reasons are the doc comment of
`ExportFailure`. An exception of any other kind is a defect, and not a degraded result. LSP4J
answers it with `InternalError`, with the stack trace in `data` (`Coordinator.exportResult`).

`xdl.listScriptsJson` answers a root that no manifest covers with an empty `scripts`, and succeeds.

### 6.4 Why two exports evaluate on the writer

`xdl.effectiveJson` and `xdl.contributionsJson` evaluate the document on the writer, from its
current text, universe and defaults, and do not read the cache (`Coordinator.effectiveForExport`).
When an export runs, the cache may hold no tree, as right after a `didOpen`. It may also hold the
tree of the text before an edit not yet evaluated, the last good tree of a text that no longer
evaluates, or the tree of the same text under defaults or a universe since replaced. A read of the
cache on the writer cannot tell these apart from the tree of the current text. An evaluation on the
writer is of exactly what the export is asked about. A client can then send `didOpen` and the
command with no pull of diagnostics between them.

### 6.5 The contributions of a context with no defaults host

The contributions that `xdl.contributionsJson` lists are those that the evaluation of the document
projects. In a context with no defaults host, the evaluation projects none, so the tree holds none
of the document's own rules. The code does not meet the rule there today. The export reads the
defaults that hover shows, and lists the document's own rules as contributions that the tree does
not apply. A plugin's descriptor is the exception, since both read its authoring resolution. The
`TODO` of `Coordinator.defaultsEnvironmentForHover` marks the work.

## 7. The custom features of a server

### 7.1 The announcement

A feature that is not the language's own comes from a server extension
(`xdl.lsp.extension.ServerExtension`), and a server carries the extensions that its host put on its
classpath. A client can therefore meet a server without an extension that it uses, or with another
version of one. The server announces the features that it serves in its answer to `initialize`,
under `capabilities.experimental`, the field that LSP 3.17 leaves to a server's own capabilities:

```json
{"xdl": {"features": {"classRef": 1, "editPlanner": 1, "editorModelChanged": 1}}}
```

`features` maps the name of each feature to its version, an integer. The server always sends the
object, with an empty `features` when it carries no extension that announces one
(`Capabilities.announcement`). Its own commands and exports are not features: every `xdl-lsp` serves
them, and the exports carry their own version (§6.2).

### 7.2 What announces a feature

An extension names the features that it serves through `ServerExtension.features`, a map from a
name to a version, empty by default. The server merges the maps of the extensions that it loaded
(`ServerExtensions.features`). Two extensions may announce one feature at one version. Two that
announce it at two versions fail the start of the server, with a message that names both
extensions, the feature and the two versions, as two extensions that declare one command do. A
feature then has one version in a server, and a host that puts two versions of one extension on a
classpath sees it at the start, and not as a client that reads the wrong one.

### 7.3 The features

| Feature | Version | Extension | What it covers |
|---|---|---|---|
| `editPlanner` | 1 | `:xdl-lsp-planner` | the commands `xdl.editorModel`, `xdl.editorModelDump`, `xdl.planEdit` and `xdl.planEdits` with their arguments (`PlannerCommands`), and the wire forms of the model, the ops and the plans (`EditorModelJson`, `EditOpJson`) |
| `editorModelChanged` | 1 | `:xdl-lsp-editor` | the notification `xdl/editorModelChanged`, its params and its option (`docs/specs/visual-editor-model.md` §12) |
| `classRef` | 1 | gradle/gradle's `xdl-lsp-extension` | the marker of a `ClassRef` slot with its option (`docs/specs/intellij-lsp4ij-plugin.md` §4.9), and the class fields of the model (`docs/specs/visual-editor-model.md` §5.1) |

The model of the visual editor has no format marker of its own, and its wire form takes its version
from `editPlanner`, and not from the export marker that its payloads carry (§6.2). `classRef` covers both the marker and the class fields, since one module serves
both from one reading of a slot (`GradleServerExtension.features`).

### 7.4 The versions

A feature's version rises only with a change that breaks a client of that feature. A change that a
client can ignore, such as a new field of a payload or a new optional argument, never raises it.
This is the rule of the export format (`ExplainCommands.EXPORT_FORMAT`). A version is a JSON number
whose value is an integer in the range of a 32-bit signed integer, and a client reads any other
entry, such as `1.5`, `4294967297` or `"1"`, as a version that it does not speak, which it names as
the server sent it. A client requires an exact match of the version that it speaks, and reads any
other version, older or newer, as a feature that the server does not serve. A server that announces
nothing under `xdl` serves none of the features: no released server predates the announcement.

### 7.5 The names and the clients

The names and versions of the two features of the visual editor are constants of
`:xdl-editor-model` (`EditorFeatures`), which the planner, the editor's extension and the IntelliJ
plugin share. The plugin depends on that module, and it then speaks the versions of the module that
it bundles. `classRef` is gradle/gradle's (`GradleServerExtension.FEATURE`). The clients that cannot
depend on the module of a feature mirror its name and its version as values: the plugin mirrors
`classRef` and the two keys of the announcement (`XdlServerFeatures`), and `xdl-lsp-client` mirrors
`editPlanner` and the two keys (`Main.kt`). A test that reads a real server holds each mirror: `StructuredEditSpec` of
`:xdl-lsp-client` against the image of `:xdl-lsp`, `XdlPluginRegistrationTest` of the plugin against
the server that it bundles, and `XdlToolsIntegrationTest` of gradle/gradle's `xdl-integ-tests`
against the `tools/bin/xdl-lsp` of a distribution.

The IntelliJ plugin gates its Visual tab, its class names and its live refresh on the announcement
(`docs/specs/intellij-lsp4ij-plugin.md` §4.13). `xdl-lsp-client` gates `model` and `edit` on
`editPlanner` (`docs/specs/edit-planner-for-agents.md` §4.2). The VS Code, Neovim and Emacs packages
read no announcement, since they send only the server's own commands, `xdl.explainValue` and
`xdl.showEffectiveDefinition`.

## 8. The warning of a stale sync

The universes of a synced build come from the manifest of its last sync (§1). Two states of the
documents make that manifest suspect, and the server reports each once for a context and a
generation, unless the option below is set:

- a change of a declared defaults host, such as a settings file: an edit of the open document, or
  a change on disk of the closed file (`warnIfSyncMayBeStale`);
- a plugin descriptor whose live `plugins` list holds other ids than the manifest
  (`warnIfPluginAuthorityMayBeStale`, `docs/specs/presets-spec.md` §15.1).

The server sends the report as a `window/showMessage` warning that names the `xdl-gradle-sync`
command. A user of an editor reads it, and runs the command.

With the boolean initialization option `syncMayBeStale`, the server sends the notification
`xdl/syncMayBeStale` in place of the warning (`SyncStaleness`, `SyncMayBeStaleParams`). A client
sets the option when it can offer the sync itself. The IntelliJ plugin makes the IDE offer to load the
changes of the build, and it runs the sync after the Gradle sync of that offer. Where it can make
no offer, it shows `message` (`docs/specs/intellij-agent-integration.md` §5.3).

With the option, the server does not stop at the first report of a context and a generation. It
sends the notification for each change of a declared defaults host that can make the manifest
stale, and the client decides which of them it acts on:

- each edit of the open document, with `onDisk` false;
- each save of the open document (`textDocument/didSave`), with `onDisk` true;
- each change on disk of the closed file, with `onDisk` true.

So a client that syncs by itself needs no watch of files of its own: a report with `onDisk` true
says that a sync now reads the change. `first` is true for the first report of a context and a
generation, which is the report that the warning replaces, and a client that shows `message` shows
it for that report only. The report of a plugin descriptor stays one for a context and a
generation, since the server finds that state when it resolves a context, and not at a change.

The params of the notification:

| Field | Value |
|---|---|
| `reason` | `hostEdited` or `pluginsChanged` |
| `root` | the path of the directory of the edited document, which is the directory of the build for a settings file, or null when the server names none |
| `uri` | the edited document, for `hostEdited` |
| `plugins` | the ids of the plugins, for `pluginsChanged` |
| `onDisk` | whether the change is on disk, where a sync reads it; false for `pluginsChanged` |
| `first` | whether this is the first report of the context since its manifest loaded |
| `message` | the sentence of the warning, for a client that shows it |

The option is not a feature of §7, since no server extension sends the notification. A server
older than the option ignores it and sends the warning.
