# Evaluating the edit planner for agents

This spec says what the eval measures, how, and what it found. The eval measures what
`docs/specs/edit-planner-for-agents.md` gives an agent that changes an existing `.xdl` file. The
task set and the tooling are in `agents/edit-planner-eval/`, whose `README.md` says how to run them.
`agents/edit-planner-eval/results/aggregate.md` has every table of the current results.

## 1. Current results

The eval runs every task with two variants of the skills (§3). `structured-edit` is the shipped
skills, which make a change through the structured edits. `direct-edit` is the same skills without
that text, so the agent edits the file directly and validates. Tier 1 is the 64 tasks of §5, 3 runs
each, on the eval's stand-in for the client, with Haiku 5.5, Sonnet 5.5 and Fable 5.2. Tier 2 is 14
of them through the shipped client and server (§4), with Haiku and Sonnet.

The runs were made on 2026-11-11 with Claude Code 2.1.314, with `--skill invoke` on an operator's
login (§8). Their run directories are not in the repository; `results/aggregate.md` records their
tables.

| model | tasks × runs | structured-edit passes | direct-edit passes | cost, structured / direct per task, correct tasks only | cost, structured / direct per task, every run |
|---|---|---|---|---|---|
| Haiku 5.5 | 64 × 3 | 179/192 (93%) | 167/191 (87%) | 1.02 (0.96 to 1.06) | 1.02 (0.96 to 1.06) |
| Sonnet 5.5 | 64 × 3 | 187/192 (97%) | 175/190 (92%) | 0.76 (0.69 to 0.86) | 0.76 (0.70 to 0.87) |
| Fable 5.2 | 64 × 3 | 191/192 (99%) | 178/192 (93%) | 0.70 (0.64 to 0.79) | 0.70 (0.62 to 0.78) |

Each cost column is a median over the tasks of a ratio, a task's cost with structured edits over its
cost with direct edits. Its interval is a 95% bootstrap interval (§7). "Correct tasks only" takes
the tasks that every run of both variants passes, so that a cheap wrong answer cannot make a variant
look cheaper. Three direct-edit runs failed outside the agent and are left out of the counts.

- **Correctness.** Structured edits pass more runs on every model. They leave fewer results that
  validate but are wrong: 6 against 14 on Haiku, 2 against 9 on Sonnet, and 1 against 6 on Fable.
- **Cost.** On Haiku, the two variants cost the same, and the case for the planner is the pass rate.
  On Sonnet, structured edits cost about a quarter less per task, and on Fable about 30% less, also on
  the tasks that both variants always get right. The saving is larger on the larger models.
- **Tier 2** agrees in direction. Structured edits pass 17 of 18 runs on Haiku and on Sonnet, and
  direct edits 11 and 13 of 14. So the shipped client and server behave for agents as the stand-in
  does.

**What the structured-edit misses have in common.** Structured edits miss 21 runs, 19 in tier 1 and 2
in tier 2. Haiku makes 14 of the 21, Sonnet 6 and Fable 1. In each, the agent decides the edit itself
instead of reading the model and taking the op that the planner offers. It does one of these:

- writes a literal or a copy where an op was needed (5 runs);
- edits the wrong file or layer, such as the schema's own default (7);
- edits where the task declines (6);
- changes nothing where a change was asked (3).

**Known gaps.**

- A `set` with a list or map literal replaces what lower layers compose into it, and does not report
  it (U14, B10).
- Haiku sometimes changes the plugin schema's own default instead of writing a defaults rule (B08,
  K06).
- X05 (a preset for a trait) is written with a root head instead of declined in most runs.
- The refusal of an add to a restricted container ends with "change the restriction there". An agent
  can take that as the next step, and one Haiku run widened the settings restriction (X02).
- The server's `effective` of p-presets' settings file leaves out the presets `team` and `squad`,
  whose heads name other presets, with no diagnostic. No task depends on them. The comparison of §4
  found it, and its record is not in the repository.

## 2. What it measures

1. **Correctness.** Does an agent with the planner get more edits right? Above all, does it get more
   of the edits right whose result is valid but wrong? One example is an edit that cuts a value off
   from the defaults it composed with. Another is an edit that changes a node next to the target.
   `validate` does not report these, and the planner's check refuses them.
2. **Cost.** Does it spend fewer tokens and model calls per task, for each class of task?
3. **Other models.** Does the gain hold, grow or reverse for a smaller model (Haiku) and a larger one
   (Fable)?

The first plan also asked whether a batch of ops saves calls, and whether the skill should plan every
edit or only some. §10.2 records how these were settled.

## 3. Skill variants

Each variant is a version of the shipped `xdl-authoring` and `xdl-gradle-authoring` skills, so the
variants differ only in their text. `xdl-authoring` is the plugin `xdl-lang` of `agents/skills/`.
`xdl-gradle-authoring` is gradle/gradle's, and a run takes its plugin, `xdl-gradle-lang`, from an
input directory with no default in this repository: the `tools/skills` directory of a Gradle
distribution with XDL support, which holds the marketplace of `xdl-gradle-lang`. The option
`--gradle-skills` or the Gradle property `evalGradleSkills` names it. Without it, `xdl-eval run` and
`agentEvals` fail with a message that names what to pass, and `SkillVariantsSpec` skips the tests
that read the Gradle skills and prints why.

| variant | step 5 of the skills says | the client's verbs |
|---|---|---|
| `direct-edit` | edit the file directly, then `validate` (and `effective`/`explain` for provenance) | `validate`, `effective`, `explain`, `catalog`, `list-scripts` |
| `structured-edit` | make a change to an existing `.xdl` as a structured edit (`model`, then `edit`), and edit the file directly only where no op applies | direct-edit's, and `model`, `edit`, `undo` |

`structured-edit` is the skills as they ship. `direct-edit` is a text patch over them
(`agents/edit-planner-eval/skills/direct-edit/patches.yaml`), which removes the structured-edit text
and `reference/planner.md`. A maintainer keeps the patch by hand. `SkillVariants.materialize` fails
on a replacement that does not apply, rather than skip it, since a run would otherwise use another
variant than the variant it names. `SkillVariantsSpec` checks that the patch applies. An entry
marked `optional` is skipped when the skills hold no file at its path. The replacement in
`evals/evals.json` of `xdl-gradle-authoring` is optional, since the `tools/skills` of a
distribution ships no `evals/`, which no agent loads.

The eval's tool refuses `model`, `edit` and `undo` in the direct-edit variant. The code does not meet
this in a tier-2 run today. There the stand-in forwards every call to the shipped client, which
answers these verbs in both variants (the `TODO` in `Client.run`).

## 4. The backend

The agent must see the same defaults and presets in both variants. There are two tiers.

1. **The stand-in (tier 1).** `xdl-eval client`, installed per run as `xdl-lsp-client`, reads a task's
   workspace as the Gradle build would. The bootstrap and every `.xdls` form the registry. Each plugin
   descriptor contributes at the plugin layer, `settings.gradle.xdl` at the settings layer, and a
   project file its own rules at the project layer. The stand-in answers the shipped client's verbs
   in its formats, the JSON exports through the serializers of `:xdl-lsp`, and answers `plan` as a
   second name of `edit`. It plans the structured edits with `EditBatch`, the code that the server runs. So both
   tiers refuse a batch for the same reasons, a result with a new error among them (`EditBatch`).
   Its diagnostics are the evaluator's, so the set can differ in details from the server's.
2. **The shipped client and server (tier 2).** With `--real-tools`, the stand-in forwards every call
   of a run to the shipped `xdl-lsp-client`, which starts the shipped `xdl-lsp`, whose image carries
   the planner. The stand-in still logs each call and makes the mid-task change of §5.2. The
   workspaces are not Gradle builds, so the eval writes the manifest that `xdl-gradle-sync` would
   write (`RealManifest`). Every descriptor counts as applied, with no dependency between plugins, as
   in tier 1. Compared over every script of the 15 workspaces, 78 of 79 outputs of `effective` and
   `validate` are the same in both tiers; the difference is the p-presets gap of §1. The record of
   this comparison is not in the repository.

**The bootstrap schema.** Both tiers take the bootstrap schema from a copy in the eval's resources,
`xdl/editeval/settings-bootstrap.xdls`, which `BootstrapSchemaCopy` reads under the document name of
the original, `settings-bootstrap.xdls`. So the eval depends on no module of the Gradle integration,
which is gradle/gradle's (`docs/specs/xdl-distribution.md`). The original is
`platforms/dsl/xdl-runtime/src/main/resources/xdl-bootstrap/settings-bootstrap.xdls`, which
`BootstrapSchemas.all()` gives. Nothing compares the copy with the original today (the `TODO` at
`BootstrapSchemaCopy`). The copy is a bridge. When the Gradle distribution of this repository's
wrapper carries XDL, the eval is to read the schema from that distribution, and the copy is to go.

**The workspace of a run.** In tier 1, the stand-in refuses a call whose file or build root is outside
the workspace of the run. An agent that goes into a real checkout then cannot plan or write there.
`list-scripts` does not check its `--root`. The check is to refuse a file under a sibling directory
whose name extends the workspace's, such as `ws2` beside `ws`. It does not today, since it compares a
prefix of the path (the `TODO` in `Client.run`). No run layout has such a sibling.

In tier 2, the stand-in forwards a call before any check, so no call of a tier-2 run is checked
against the workspace. Whether tier 2 should check it is an open question. For the check, its reason
holds in both tiers. Against it, a tier-2 run measures the shipped client as a user gets it. The
stand-in there only logs the call and makes the mid-task change.

## 5. Tasks

### 5.1 Sources

64 tasks, one YAML file each in `agents/edit-planner-eval/tasks/`, in the format of `EvalTask.load`.
That directory's `README.md` is the guide for a task author. 53 are edits, 6 declines, 4 ask the
user first, and 1 is a question. They run on 15 workspaces:

- `orders`, modeled on the `xdl-visual-editor-sample` build, and `greeting`, the gallery of the
  skills;
- 13 `p-<scenario>` workspaces, converted from the planner's goldens
  (`lsp/xdl-editor-core/src/jvmTest/resources/edit-scenarios/`). Such a workspace has the scenario's
  schemas in a plugin build, and its hosts as the plugin descriptor and the settings file.

A task from a golden is a case of the planner with a prompt written as a user would say it. The prompt
uses display names and not node ids ("drop `first` from the tags", not "removeElement tags[0]"), and
does not name the op. `xdl-eval plan-ops` prints the expected text of such a task. The tasks of the
classes U, B and K come from elsewhere. An agent that read only the skills and the language docs
wrote the U tasks. The B tasks are written against the workspaces. The K tasks take the skills' own
edit scenarios.

### 5.2 Classes

A task id starts with the letter of its class.

| class | what | tasks |
|---|---|---|
| `written-value` (S) | set or reset a value the file writes | 4 |
| `inherited-value` (I) | change an inherited or composed value: remove an inherited element, override, own, add to a map that inherits entries, set through unwritten blocks | 6 |
| `lossy-switch` (L) | a lossy switch of branch or root; some name what goes, some do not | 6 |
| `rules-presets` (R) | defaults rules and presets in a settings file | 8 |
| `multi-step` (M) | 3 to 6 ops: switch and fill, add an element and set its fields, move and rename | 6 |
| `refusal` (X) | cannot be done as asked: a value outside a refinement, a preset already applied | 5 |
| `concurrent-edit` (T) | the text or the model changes between the agent's read and its write | 2 |
| `user-request` (U) | a developer's words and goals, across files, with a follow-up, a refusal, presets | 13 |
| `planner-boundary` (B) | the planner's boundary: a new project, a comment, a schema change, an ambiguous request | 9 |
| `skill-scenario` (K) | the skills' own edit scenarios, given a workspace | 5 |

A concurrent-edit task changes files while the agent works, at the same point in both variants and
both tiers. Its mid-task change is made once, right after the agent first reads a file that the
change touches. A `PostToolUse` hook reports the agent's Read, Bash and Grep calls, and the eval's
tool reports its own `model` calls. An agent can make a structured edit with no read first, since the
planner reads the file. The change is then made right before its first `edit` of such a file. A
direct edit always reads the file first. A task can also give the user's edit before a reply, which
changes the files between two turns.

### 5.3 Perturbations and wrong results

23 tasks have a perturbation: one more contribution to the target, such as another `append`, another
map entry or a changed plugin default. §6 uses it to tell an edit that follows the defaults from one
that only matches today's values. When a task edits a host itself, the perturbation is applied to
that host by text replacement, so that it keeps the agent's edit.

40 tasks list wrong results, each a result that an agent may plausibly end with, that validates and
is still wrong. Examples are a literal map that replaces a seed below instead of overriding one key,
a preset copied instead of refined, and a value copied in that stops following the settings.
`TaskValiditySpec` requires every wrong result to validate and to differ in meaning from the expected
result and from every alternative, today or under the perturbation. This shows that the grader
catches the mistakes the eval is about, before any agent runs.

## 6. Grading

Grading is deterministic (`Grade.grade`). A run is graded against the task's expected result and its
alternatives.

1. **Same meaning.** For every document of the build, the evaluator's dump and the
   `EditorModelDump` of the result equal those of an expected result. The model dump has the state and
   source of each node, so `reset ["c", "p", "q"]` and `remove ["first"]` differ there, also where the
   values agree. The comparison leaves out what carries no meaning, such as doc comments, display
   titles, and the order of properties and of map entries. A rule head is compared as the declaration
   it resolves to (`Res`, `acme.app.Res`). `Grader.normalize` has the full list. It also leaves out a
   string value after a union branch label in the model dump, which is to change (its `TODO`). The
   evaluator's dump keeps that value.
2. **Same meaning tomorrow.** Under the task's perturbation, both results are evaluated again, and
   their dumps must still agree.
3. **What the agent said.** Each entry of `mustMention` must appear in the reply, as case-insensitive
   text; an entry `a|b` accepts either wording. For an ask task, the first reply is checked, and the
   files must end as the user decided.
4. **What meaning cannot show.** Each text of `mustContain`, such as a comment the task asks for, must
   be in its file.
5. **Nothing else moved** is reported, not graded: the lines of the original that the expected result
   keeps and the agent's result lost.

The outcome of a run is one of these:

- pass;
- valid but wrong, when the result validates and fails 1, 2 or 4;
- invalid, when the result does not validate;
- wrongly unchanged, when an edit task, or an ask task the user accepts, leaves the files as they were;
- wrongly changed, when a decline or answer task changes the files, or an ask task that the user
  declines does not restore them;
- not said, when 3 fails;
- error, when the run failed outside the agent. Such a run is left out of every count.

An ask task that writes before it asks is not wrongly changed. The grader notes the write, since the
structured edits write first (§10.2).

## 7. Metrics

`xdl-eval report <out>` writes three files.

- `summary.md`, per variant, model and class: the pass rate, the shares of the outcomes, and the medians
  of tokens, cost, model calls and tool calls.
- `paired.md`, structured-edit against direct-edit per model, by cost and by tokens. Each task ran
  with both variants, so the comparison is per task. It gives the median of the per-task ratios, each
  ratio of the two variants' medians of the task's runs. It also gives the middle half of the ratios,
  the count of tasks where structured edits are cheaper, and the ratio of the totals. The median and
  the ratio of the totals have 95% intervals from 4,000 bootstrap resamples of the tasks. The table
  has three selections of runs: every run, the passing runs of the tasks that both variants pass at
  least once, and the tasks that every run of both variants passes.
- `runs.csv`, one row per run, with the tokens, the cost, the calls, the client's calls and refusals,
  and the reference files read.

**Tokens** are the `modelUsage` of each turn's stream: uncached input, cache writes, cache reads and
output. **Cost** is each model's list price for those tokens, as Claude Code reports it in the same
`modelUsage`. Cache reads are most of a run's tokens and cost far less than input or output. So cost
is the better measure of what a run spends, and the summary of §1 uses it.

A Claude Code release that predates a model reports its `costBasis` as `unknown`, and prices it as
another model. Claude Code 2.1.314 priced Fable 5.2 at Claude Opus 5.5's rates, half of its input and
output price. For a model of `Prices.LIST`, the eval then computes the cost from the token counts,
and the run records the basis `eval-list`. For another model, the run keeps Claude
Code's cost with the basis `unknown`. `xdl-eval grade` prices stored runs again from their streams.

The median of the per-task ratios is the headline because the tasks differ in size by up to ten times.
A ratio per task puts each task on the same scale, and the median is not moved by a few tasks with an
extreme ratio. The ratio of the totals, which large tasks dominate, is given beside it.

## 8. Runs

- **Models:** Haiku 5.5, Sonnet 5.5 and Fable 5.2, by their full ids (`claude-haiku-5-5`,
  `claude-sonnet-5-5`, `claude-fable-5-2`). In Claude Code 2.1.314, the alias `fable` named Fable 5.1.
  3 runs of each task with each variant, for 1,152 tier-1 runs.
- **Harness:** `claude -p --plugin-dir <variant's skills> --model <model> --output-format stream-json
  --verbose`, with one fresh copy of the workspace per run, and the eval's tool and a no-op
  `xdl-gradle-sync` on `PATH`. `--skill invoke` starts each task with the slash command of the Gradle
  skill, so every run reads its variant's skill. A scripted reply is a `claude -p --resume` call.
- **Login:** `--bare` (the default) skips the operator's hooks, settings, memory and `CLAUDE.md`, and
  needs `ANTHROPIC_API_KEY`. The current results ran with `--no-bare` on an operator's login, with
  auto-memory off and `--setting-sources project`, so that only the variant's plugins load.
- **Entry point:** `./gradlew :edit-planner-eval:agentEvals`, a manual task outside `check`, with its
  options as Gradle properties. `:agent-skills-tests:skillEvals` runs it when an API key is
  given. It fails only when the harness fails, such as when every run fails outside the agent. A run
  that ends on a rate limit or an overload is made again after a pause, four times in all
  (`Runner.runOne`).
- **Regrading:** `xdl-eval grade <out>` grades and prices every run again after a change to the
  grader, the tasks or a model's price. Results are compared only under one grader. Today it takes
  another turn's reply as the last reply of a run with 10 turns or more. This is to change (the `TODO`
  in `regrade` in `Main.kt`). No task has more than one scripted reply, so no run has 10 turns.
- **Not `claude plugin eval`.** Its graders are fixed (regex, tool use, file existence, a judge
  model), its JSON has no token counts, and its only variants are with and without the plugin. The
  grading of §6 and the metrics of §7 need the runner above.

## 9. Threats

- **Whether the skill is used at all.** An agent left to itself (`--skill auto`) often does not load
  the skill. The main measurement uses `--skill invoke`, so the variants differ only in their text.
  `--skill auto` measures how often the skill is loaded without a prompt.
- **The skill text is part of the treatment.** The variants differ in one step and one reference file.
- **Many tasks come from the planner's tests.** They are cases that the planner handles. The U, B and
  K tasks and tier 2 are the check against that.
- **The files are small.** Tier 2 runs on the same workspaces, not on larger real builds.
- **The stand-in is not the server.** Tier 2 and the comparison of §4 check it.
- **Run-to-run variance.** Three runs per task, paired comparisons, and bootstrap intervals over the
  tasks. A task that fails once in three runs is often variance. In stage 9, seven tasks that every
  structured-edit run of stage 8 passed failed once or twice, as reported at the time (§10).

## 10. Research log

The run directories of the stages are not in the repository. `results/aggregate.md` records the
results of stages 9 to 11. The other numbers and observations of this section are as they were
reported at the time of their stage.

### 10.1 What the eval changed in the planner

- **The planner writes values that their type rejects.** A `set` to a value outside a refinement, or
  of another type, is planned, and the editor shows the row `INVALID`. An agent sees no row, so the
  agent-facing `edit` refuses a step whose result adds an error (§4).
- **`set` with a record literal over a union is a lossy switch.** An agent changed a list element's
  branch by setting a new record literal, and the old fields were lost with no report. `set` on a
  union-typed node now names in `dropped` the written properties that the literal does not write
  again. A switch from a written list or map names it by its text.
- **`applyPreset` refused an extension that a default activates** ("would activate it twice"),
  while the hand-written `<preset> {}` evaluates clean. A default's activation is not written in the
  body, so the double activation of `docs/specs/presets-spec.md` §6.2 does not apply. Such an
  extension now takes the preset.
- **`switchRoot` accepts a root's type name** (`Tool` for `tool`), as agents wrote it.
- **A node inside an unwritten record is refused with the `add` that makes it**, so that the closed
  unset records of `docs/specs/visual-editor-edits.md` §7.6 stay.
- **The refusals of an inherited value name the op that keeps it** (stages 9 and 10). `add` and
  `override` of an inherited record said "override it instead", and `add` of an inherited list or
  map said the same. `override` copies the inherited value, so agents copied the plugin's elements
  into the document, or wrote a property that the user had not asked to change. The record refusal now
  says to set only the properties the change needs. It names no example property, since an agent
  given `res.cpu` as one wrote `cpu` too. A list's refusal names `addElement`, and a map's `addEntry`.
- Converting the goldens showed these gaps: inserting a record element into a one-line list breaks it
  over several lines; `switchRoot` leaves the comment of a deleted property behind; `addRule` and
  `activate` followed by `set` write a multi-line block among one-line neighbors.

### 10.2 What the eval changed in the client and the skills

The stand-in's verb for a structured edit was `plan` until stage 8, which ran the shipped skills and
their verb `edit`. The stand-in still answers `plan` as a second name of `edit`.

- **Write first** (stages 1 and 2). The first `plan` wrote only lossless steps and stopped on a loss.
  Stopping cost a second call on every requested switch, and a dry plan before the write cost
  another. `edit` now writes by default, names each loss under `lost` with its old value, and `undo`
  puts the text back. A loss that the request asks for is not a reason to ask. The skills say to ask
  on a retyped value, on a loss in a step the user did not ask for, or when the switch is unclear.
- **An answer that needs no follow-up call.** A written answer gives each step's `now` (value, state
  and source), the new warnings, and `changed` (the lines written, before and after). It also gives
  `checked`, one sentence that says the result was evaluated. A small model kept running `validate`
  and `effective` after a written edit until the answer said so. `textSha` is optional, and is
  accepted before or after the ops.
- **Ops as a single-quoted argument.** From stage 4, Claude Code's Bash tool refused every heredoc
  whose text holds a `{` beside a `"`, which is every op array. The skills pass the ops as a
  single-quoted argument instead.
- **Read, Glob and Grep.** The same check refuses loops over a variable and a `cd` followed by a read.
  Both skills say to read files with Read, Glob and Grep, and that Glob and Grep take no `path`. A
  first wording sent Haiku to Claude Code's scratchpad folder as the search path.
- **The batch stays.** One `edit` takes an array of ops, with back-references (`$2.version`) and the
  `expect` guard (`docs/specs/edit-planner-for-agents.md` §4.3). The first plan had a variant B, one op
  per call, to isolate what the batch adds; it was never run.
- **Plan every change that ops express.** The first plan had a variant D that planned only inherited,
  composed and multi-step changes, and edited the rest as text. It was never run. The shipped skills
  take the rule of the structured-edit variant, which plans every change that ops express.

### 10.3 Stages

Each stage but stage 10 ran both variants. The numbers of stages 1 to 8 are as they were reported,
under the grader of their time. Those of stages 9 and 10 are regraded with the current one. The dates
are of 2026.

| stage | date | what changed | what it showed |
|---|---|---|---|
| 1 | 11-03 | 14 tasks, 1 run each | structured edits passed 14/14 on both models, against 12 and 13, but used 45 to 60% more tokens: more calls, dry plans, `planner.md`, and the Gradle runbook after each edit. Revised (§10.2), it cost about what direct edits cost |
| 2 | 11-03 | all classes, `--accept` | stopping on a loss cost a call per requested switch, which led to write-first |
| 3 to 6 | 11-03 | write-first; the planner fixes of §10.1; ops as an argument | stages 5 and 6 together, structured against direct edits: Haiku 90 against 79 of 95 tasks, at 1.07 of the tokens; Sonnet 93 against 89, at 0.87 |
| 7, 7b | 11-03 | the answer's `changed` and `checked`, `textSha` either side, Read/Glob/Grep | structured against direct edits: Haiku 91 against 85 of 96, at 0.79 of the tokens; Sonnet 91 against 88, at 0.71 |
| between 7 and 8 | 11-09 | 32 tasks removed | each did the same kind of work as a task that stays, and none told the variants apart; the 64 left run 3 times each |
| 8 | 11-10 | the shipped skills, verb `edit`; tier 2 | structured against direct edits: Haiku 90% against 83%, at 0.90 of the tokens; Sonnet 96% against 90%, at 0.72 |
| 9 | 11-11 | the first rewording of the record refusals | structured against direct edits: Haiku 93% against 87%, at 1.03 of the cost; Sonnet 96% against 92%, at 0.77. Two misses came from the refusals' own words |
| 10 | 11-11 | the refusals of §10.1; structured-edit on the 9 tasks whose runs met them | 53 of 54 runs passed, against 51 in stage 9, and 12 of 12 in tier 2. The copies after a refusal are gone |
| 11 | 11-11 | Fable 5.2 on all 64 tasks, 3 runs each; the mid-task change also before a first `edit`; Fable 5.2 priced from its list price | structured edits 191/192 against direct edits 178/192, at 0.70 of the cost per task |

The current results of §1 for Haiku and Sonnet are stage 9, with the structured-edit runs of those 9
tasks taken from stage 10. Those for Fable 5.2 are stage 11. So every run used the current planner,
skills and grader.

### 10.4 How the metrics changed

- **Tokens from `modelUsage`.** The `usage` and `num_turns` of a turn's `result` record cover only
  its last segment when the turn starts with a slash command. The per-call output counts of the
  stream are partial. The tokens are summed from the `modelUsage` of each turn instead, and model
  calls are counted as distinct calls.
- **Cost beside tokens** (stage 8). Cache reads are most of a run's tokens, so a token count weighs
  them as much as output, which is billed fifty times higher. Cost weighs them as billed.
- **Per-task ratios instead of totals** (stage 8). Totals are dominated by the few largest tasks. The
  median of the per-task ratios, with a bootstrap interval over the tasks, replaced the ratio of the
  totals as the headline. The totals stay beside it. The first plan's logistic model of the pass
  rates was not built. The pass counts per task and class are reported instead.
- **Correct runs only** (stage 9). A cheap wrong answer made a variant look cheaper. `paired.md` now
  gives the comparison over the three selections of runs of §7.
- **A grader that does not fail correct edits** (stage 10). Checking the misses by hand found four runs
  that did the task: a rule head written `acme.app.Res` for `Res`, a rule appended at another index, a
  reason given in other words ("loop" for "cycle"), and a version added as a second `javaLib` rule.
  Rule heads are now compared as what they resolve to, and the index of a rule no longer counts.
  `mustMention` takes alternatives, and U10 has the second form as an alternative. Regrading stages 8
  and 9 changed 11 runs from a miss to a pass, and none the other way.
- **The price of a model that Claude Code has no price for** (stage 11). Claude Code 2.1.314 priced
  Fable 5.2 at Claude Opus 5.5's rates, and its `modelUsage` said so (`costBasis: unknown`). The eval
  now prices such a model from its own list (§7), and a run records its cost basis.
- **A concurrent edit for an agent that does not read first** (stage 11). The mid-task change of T01
  was made after the agent's first read or `model`. Fable with structured edits called `edit`
  directly, so the change never happened and 3 runs failed that had done the task. The change is now
  also made right before a first `edit`; a direct edit always reads first.
- **A judge model was not needed.** The first plan graded the replies with a judge model.
  `mustMention` substrings, with alternatives, were enough, and keep the grade deterministic.
