# The edit planner eval

The module builds `xdl-eval`, the program that runs the eval of `docs/specs/edit-planner-eval.md`. The
eval measures whether an agent that edits `.xdl` files through the edit planner gets more edits right,
at what cost, and for which models. `xdl-eval` runs Claude Code through the tasks of `tasks/` with
each variant of the skills, grades each run, and reports the results. This README is the program's
user documentation, for a maintainer who runs the eval. The guide for a task author is
`tasks/README.md`.

| path | what |
|---|---|
| `workspaces/` | the builds that the tasks edit: `orders`, `greeting`, and one `p-<scenario>` per converted planner golden |
| `tasks/` | 64 tasks, one YAML file each |
| `skills/direct-edit/patches.yaml` | the patch that removes the structured-edit text from the shipped skills, for the direct-edit variant |
| `results/aggregate.md` | the tables of the current results, which are changed only by a new run |
| `src/main/` | `xdl-eval`: the stand-in for `xdl-lsp-client`, the runner, the grader and the report |
| `src/test/` | the check of the tasks, of the patch, and of the grader, the mid-task change, the paired comparison and the prices |

## Usage

```
usage:
  xdl-eval client <verb> …                         the xdl-lsp-client stand-in (installed as xdl-lsp-client)
  xdl-eval plan-ops <workspace> <document> <ops>   plan ops in order over a workspace document; prints the text
  xdl-eval run --out <dir> --variant <direct-edit|structured-edit,…> --model <model,…> [--runs <n>] [--tasks <id,…|class:<name>,…>]
               [--jobs <n>] [--max-turns <n>] [--skill auto|invoke] [--api-key-file <file>] [--no-bare]
               --gradle-skills <dir> [--real-tools <bin>:<bin> [--real-java <jdk>]]
                                                   run agents through tasks with every skill variant
                                                   and model given;
                                                   each run writes run.json
  xdl-eval grade <out>                             grade and price every run under <out> again (after a
                                                   grader fix, or a model's price)
  xdl-eval report <out>                            runs.csv and summary.md from every run.json under <out>
  xdl-eval dumps <workspace>                       what the grader compares, per document
  xdl-eval manifest <workspace>                    write the schema manifest that the real client reads
```

The program prints this text on standard error for a usage error, and exits with `2`. `report` also
writes `paired.md`, which the text leaves out today. The sections below give the details that the
text leaves out.

`xdl-eval` finds the tasks and the workspaces in the directory that `XDL_EVAL_DIR` names. Without it,
it looks for `agents/edit-planner-eval/` in the working directory and in each directory above it, so
it runs from anywhere in the repository.

### `run`

`run` runs every task that `--tasks` selects, with each variant of `--variant` and each model of
`--model`, `--runs` times each. It starts the runs in a random order, so that a slow period of the
API falls on the runs of every variant and model.

- `--out <dir>` is the output directory. It must be outside any git repository, since Claude Code
  would load the `CLAUDE.md` of that repository into each run. A directory inside one ends the
  program with exit `1` and a stack trace.
- `--variant` takes `direct-edit`, `structured-edit` or both, comma-separated. `structured-edit`
  runs the shipped skills, which make a change through the structured edits. `direct-edit` runs them
  without that text, so the agent edits the file directly and validates.
- `--model` takes model names for `claude --model`, an alias such as `haiku` or a full id such as
  `claude-haiku-5-5`, comma-separated.
- `--runs <n>` is the number of runs of each task with each variant and model, 1 by default.
- `--tasks` takes task ids and `class:<name>` items, comma-separated, such as
  `class:inherited-value,U01`. Without it, every task runs. The classes are those of
  `tasks/README.md`.
- `--jobs <n>` is the number of runs at a time, 1 by default.
- `--max-turns <n>` is the `--max-turns` of each `claude` call, 40 by default.
- `--skill invoke` starts each task with the Gradle skill's slash command. Every run then reads its
  variant's skill, and the variants differ only in that text. `--skill auto`, the default, leaves
  loading the skill to the model, as in a user's session, and measures whether it is loaded at all.
- `--gradle-skills <dir>` is the directory that holds the Gradle skill plugin, `xdl-gradle-lang`,
  such as the `tools/skills` directory of a Gradle distribution with XDL support, which holds the
  marketplace of `xdl-gradle-lang`. The option has no default, and `run` without it ends with exit
  `2` and a message that names it. The base plugin, `xdl-lang`, comes from `agents/skills/`. A
  directory with no `xdl-gradle-lang` ends the program with exit `2`.
- `--no-bare` runs Claude Code on the operator's login. Without it, each run is a `claude --bare`
  run, which gets no hooks, settings, memory or `CLAUDE.md` of the operator, and needs an API key
  (see "Cost and the API key"). `run` takes no `--bare` option.
- `--real-tools <bin>:<bin>` makes the runs tier-2 runs, through the shipped client and server (see
  "Tier 2"). `--real-java <jdk>` is the JDK that runs them, by default the `JAVA_HOME` of
  `xdl-eval`.

An option given twice counts once, with its last value. An option that `run` does not take is
ignored. An argument that is not an option, or an option with no value, is a usage error.

`run` needs the `claude` command of Claude Code on its `PATH`. Each run gets a fresh copy of its
workspace, and the variant's skills as its only plugins. Its `PATH` has the stand-in as
`xdl-lsp-client`, and an `xdl-gradle-sync` that syncs nothing. Every run gets auto-memory off and
`--setting-sources project`, so that only the variant's plugins load, with or without `--bare`. The
stand-in that each run calls is the `xdl-eval` of `build/install/xdl-eval/bin/`, or the launcher that
`XDL_EVAL_LAUNCHER` names.

A turn runs for at most 30 minutes. A run that ends on a rate limit or an overload of the API is
made again after a pause, four attempts in all. The first pause is a minute, and each later one is
twice the one before. A run that ends on another error outside the agent, such as a timeout, gets the
outcome `error`. The report does not count such a run.

`run` prints a line for each run, its directory under `<out>` and its outcome. It then writes the
report of `<out>` and prints it, as `report` does.

### `grade` and `report`

`grade <out>` grades every run under `<out>` again, and prices it again from its streams, after a
change to the grader, the tasks or a model's price. It rewrites the outcome, the matched result, the
notes and the costs of each `run.json`, prints each run's new outcome, and then writes the report. It
leaves an `error` run as it is.

`report <out>` writes three files in `<out>` from every `run.json` under it, and prints the last two:

- `runs.csv`, one row per run, with the tokens, the cost, the calls, the client's calls and refusals,
  and the number of files read under a skill's `reference/`;
- `summary.md`, per variant, model and class, the pass rate, the shares of the outcomes, and the
  medians of tokens, cost, model calls and tool calls;
- `paired.md`, the cost and the tokens of structured edits against direct edits, per model, as
  ratios per task with their 95% bootstrap intervals.

What the metrics are, and why the median of the per-task ratios is the headline, is
`docs/specs/edit-planner-eval.md` §7. The outcomes are its §6.

### `client`

`client <verb>` is the stand-in for the shipped `xdl-lsp-client`, which `run` installs in each run.
It answers `validate`, `effective`, `explain`, `catalog` and `list-scripts` in the shipped client's
formats, and with its exit codes. In the structured-edit variant it also answers `model`, `edit` and
`undo` (`reference/planner.md` of the shipped skills), and `plan` as a second name of `edit`. It
reads the workspace as the Gradle build would, without Gradle (`docs/specs/edit-planner-eval.md` §4),
and plans the edits with `EditBatch`, the code that the server runs. `client help` prints its usage
on standard output.

`run` sets the environment of the stand-in in each run, with these variables:

- `XDL_EVAL_VARIANT`, the variant;
- `XDL_EVAL_ROOT`, the workspace of the run;
- `XDL_EVAL_LOG`, the call log;
- `XDL_EVAL_STATE`, the directory of the stand-in's state;
- `XDL_EVAL_MIDTASK`, the mid-task change of a concurrent-edit task;
- `XDL_EVAL_REAL_CLIENT`, the shipped client of a tier-2 run.

Run by hand with none of them, the stand-in answers as the structured-edit variant, and checks no
file against a workspace.

In tier 1, the stand-in refuses a file, or its build root, outside the run's workspace (exit `2`).
`list-scripts` does not check its `--root`.

### `plan-ops`, `dumps` and `manifest`

These are tools for a task author, described in `tasks/README.md`.

- `plan-ops <workspace> <document> <ops>` plans the ops in order over the document, a path relative
  to the workspace, and prints the final text. `<ops>` is a file, or `-` for standard input, with one
  op or a JSON array of ops. Each op's plan, or the reason it was not planned, goes on standard error.
- `dumps <workspace>` prints, for each document of the workspace, what the grader compares.
- `manifest <workspace>` writes under `<workspace>/.gradle/xdl/` the manifest and the universe files
  that `xdl-gradle-sync` would write, which the shipped client reads.

### Output and exit codes

A failure of `run`, `grade` or `report` prints its reason on standard error, prefixed with
`xdl-eval:`. A failure of `plan-ops` prints the number of the op and its reason.

| exit | meaning |
|---|---|
| `0` | done |
| `1` | `run`: every run failed outside the agent, so nothing was measured. Any command: an exception, with its stack trace, such as a task file that does not load, an `--out` inside a repository, or an unknown variant |
| `2` | a usage error, with the usage text (`report` prints its own one-line usage), or a failure with its reason, such as a missing API key or no task that matches `--tasks` |
| `3` | `plan-ops`: the planner refused an op |

`client` exits with the codes of the shipped client: `0` clean, `1` diagnostics, `2` a usage error
or a failure, `3` a refused edit, `4` a file that changed since its model or its edit.

Four behaviors are to change:

- In a tier-2 run, the shipped client answers `model`, `edit` and `undo` in the direct-edit variant
  too.
- The stand-in accepts a file under a sibling directory whose name extends the workspace's, such as
  `ws2` beside `ws`.
- The stand-in's `model` and `edit` end with exit `1` and a stack trace when the workspace's schemas
  do not build.
- `grade` takes another turn's reply as the last reply of a run with 10 turns or more. No task has
  that many.

## Running through Gradle

The Gradle task `agentEvals` builds `xdl-eval` and runs `xdl-eval run`, with its options as Gradle
properties:

```bash
./gradlew :edit-planner-eval:agentEvals -PevalApiKeyFile=<file> -PevalVariant=direct-edit,structured-edit \
  -PevalModel=haiku,sonnet -PevalRuns=3 -PevalTasks=class:inherited-value,U01
```

| property | option | default |
|---|---|---|
| `evalVariant` | `--variant` | `direct-edit,structured-edit` |
| `evalModel` | `--model` | `haiku` |
| `evalTasks` | `--tasks` | every task |
| `evalRuns` | `--runs` | `1` |
| `evalJobs` | `--jobs` | `4` |
| `evalSkill` | `--skill` | `invoke` |
| `evalOut` | `--out` | a new directory under the system temporary directory |
| `evalApiKeyFile` | `--api-key-file` | `ANTHROPIC_API_KEY` |
| `evalGradleSkills` | `--gradle-skills` | none; without it, the task fails with a message that names the property |

The task never passes `--no-bare`, and cannot make tier-2 runs. It is not part of `check`, since it
costs API usage and time and its scores vary from run to run. It fails only when `xdl-eval run`
fails, and never on a score. `./gradlew :agent-skills-tests:skillEvals` runs it with the
behavior evals of `xdl-authoring` when `evalApiKeyFile` or `ANTHROPIC_API_KEY` is set.

To run `xdl-eval` directly:

```bash
./gradlew :edit-planner-eval:installDist
export ANTHROPIC_API_KEY=…
agents/edit-planner-eval/build/install/xdl-eval/bin/xdl-eval run \
  --out /tmp/eval --variant structured-edit --model haiku --runs 3 --tasks class:inherited-value,U01,B10 \
  --skill invoke --jobs 4
agents/edit-planner-eval/build/install/xdl-eval/bin/xdl-eval grade /tmp/eval
```

## Cost and the API key

Without `--no-bare`, Claude Code runs with `--bare` and reads no login, so each run needs an API
key. `run` reads it from the file that `--api-key-file` names (a leading `~` is the home directory),
else from `ANTHROPIC_API_KEY`, and gives it only to the agent's processes. Without a key, `run` exits
with `2` before any run. With `--no-bare`, the runs use the operator's Claude Code login, and need no
key.

The cost of a run depends on the model. In the runs of the current results, made on 2026-11-11, the
median run cost about $0.01 on Haiku 5.5. It cost $0.10 to $0.12 on Sonnet 5.5, and $0.28 to $0.43
on Fable 5.2. Tier 1 there, 64 tasks with 3 runs of each variant, cost about $4 on Haiku, $44 on
Sonnet and $142 on Fable (`results/aggregate.md`).

## Tier 2

Tier 2 runs the tasks through the shipped client and server. Build their images, and pass their
`bin` directories, with a JDK 17 for them:

```bash
./gradlew :xdl-lsp:installDist :xdl-lsp-client:installDist
xdl-eval run --out /tmp/eval-real --variant direct-edit,structured-edit --model haiku --tasks U12 --skill invoke --no-bare \
  --real-tools lsp/xdl-lsp-client/build/install/xdl-lsp-client/bin:lsp/xdl-lsp/build/install/xdl-lsp/bin \
  --real-java <jdk-17-home>
```

The stand-in then forwards every call of the agent to the shipped `xdl-lsp-client`, and only logs
the call and makes the mid-task change. No call of a tier-2 run is checked against its workspace.
Each run gets the manifest that `xdl-gradle-sync` would write, as `manifest` writes it, and a
directory of its own for the sockets of its servers. The servers stop when the run ends.

## Run directories

`run` writes the skills of each variant to `<out>/variants/<variant>/`, and each run to
`<out>/<task>/<variant>-<model>-<n>/`, which holds:

- `ws/`, the workspace as the run left it, and `after-turn-1/`, the files after the first turn;
- `turn-<k>.jsonl`, the stream of each turn, and `turn-<k>.stderr`, its standard error;
- `tools.jsonl`, every call of the stand-in, with its arguments, its exit code, its duration and its
  standard error;
- `run.json`, the run record;
- `bin/` and `state/`, the tools on the run's `PATH` and the stand-in's state;
- for a concurrent-edit task, `midtask.yaml`, the mid-task change, and `before-reply-<k>.failed` when
  the user's edit before reply `<k>` did not apply.

`run.json` holds what the run was: the task, its class, the variant, the model, the client
(`stand-in` or `real`), the number of the run, and the skill mode. It holds the grade (`outcome`,
`matched`, `notes`) and whether the skill was used. It also holds the files the agent read, every
call of the stand-in, and the count of each tool's calls. Its `total`, and each entry of `turns`,
hold the tokens, the model calls, the tool calls and the cost with its basis. They also hold the
turns and the durations that Claude Code reports. The tokens come from the `modelUsage` of the
stream: uncached input, cache writes, cache reads, output and thinking. The basis is `list` when Claude Code priced the model. It is `eval-list` when the eval priced it from its
own list, and `unknown` when neither has its price.

## Checking the tasks

```bash
./gradlew :edit-planner-eval:test
```

No API key is needed for the tests, and they are run by `check`. The tests check every task
before any agent runs it, and check that the patch of the direct-edit variant applies to the
shipped skills, with the Gradle skill from the directory of
`evalGradleSkills`, as `agentEvals` takes it. The patch of `evals/evals.json` of
`xdl-gradle-authoring` is optional: the `tools/skills` directory of a distribution ships no
`evals/`, and the variant then has none. They also test the grader, the mid-task change, the
paired comparison and the prices. Without the directory of `evalGradleSkills`, the tests of
the skill variants are skipped, and their spec prints why to standard error. The tests write every
workspace's models to `build/dumps/<workspace>/`, and every task's expected models to
`build/dumps/tasks/<id>/`. What each test class checks is in its doc comment.

## For maintainers

The design of the eval, its tiers, tasks, grading, metrics and threats, with the record of its stages,
is `docs/specs/edit-planner-eval.md`. The design facts of the program are in the comments of
`src/main/kotlin/xdl/editeval/`, each at the declaration that makes it true. The usage above is the
command-line contract, and its block is held equal to `USAGE` by `ReadmeUsageSpec`.

| Fact | Home |
|---|---|
| The command line, its exit codes, and the four behaviors to change | `USAGE` and `main` in `Main.kt` |
| The stand-in: its verbs, its environment, tier 2, the workspace check, and the `TODO`s of the variant limit and the workspace check | `Client` and `Client.run` |
| How a tier-1 run reads a workspace, and the `TODO` of a registry that does not build | `TierOneBuild` and `TierOneBuild.model` |
| The manifest of a tier-2 run | `RealManifest` |
| The bootstrap schema of both tiers, a copy of the one of the Gradle integration | `BootstrapSchemaCopy`; `docs/specs/edit-planner-eval.md` §4 |
| What a run gets and keeps, the flags of each `claude` call and their reasons, the retry, the timeout | `Runner`, `Runner.runOne` and `runTurn` |
| The skill variants and the patch | `SkillVariants.materialize` |
| The task file format | `EvalTask` and `EvalTask.load` |
| The grade of a run and what the comparison of meaning leaves out, with its `TODO` | `Grade.grade`, `Grader` and `Grader.normalize` |
| The price of a turn | `Prices` |
| The report and the paired comparison | `report` in `Report.kt`, and `Paired` |
| The regrade, with the `TODO` of the order of its turns | `regrade` in `Main.kt` |
| What the module takes from each dependency, and the task `agentEvals` | `build.gradle.kts` |
