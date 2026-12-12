# Tasks of the edit planner eval

The task set of `docs/specs/edit-planner-eval.md`, for a task author. One YAML file per task, named
by its `id`. `./gradlew :edit-planner-eval:test` checks every task before any agent runs it. The
format of a task file is `EvalTask.load`, with the meaning of each key at the property of `EvalTask`
that it fills.

## Workspaces

A task edits one of the builds under `../workspaces/`:

- `orders`: four JVM projects (`api`, `service`, `worker`, `client`) and the convention plugin
  `sample.jvm` in `build-logic`. The plugin's defaults give every application an error log file and
  a Temurin 21 toolchain, and every component the slf4j API. The settings file sets Java 21, a `:warn`
  log level and `TZ=UTC` for applications, and Javadoc for libraries. It offers the `httpService`
  preset, which `service` uses.
- `greeting`: the skills' greeting gallery
  (`platforms/dsl/xdl-skills/src/main/skills/xdl-gradle-lang/.../examples/` of gradle/gradle), with
  the `com.example.greeting` plugin and the projects `app` and `greeter`.
- `p-<scenario>`: one build per converted planner golden, with the scenario's schemas in a plugin
  build, and its hosts as the plugin descriptor and the settings file.

The eval reads a workspace as its Gradle build would, without Gradle
(`docs/specs/edit-planner-eval.md` §4). A plugin build keeps its schemas and its plugin descriptor
`<plugin-id>.xdl` in `<build>/src/main/xdl/`. `./gradlew :edit-planner-eval:test` writes the models of
every document to `build/dumps/<workspace>/<path>.txt`. `xdl-eval dumps <workspace>` prints what the
grader compares (`../README.md`).

## Classes

A task's `class` says what kind of work it is. A task id starts with the letter of its class, such
as `I02` for an `inherited-value` task.

| class | id letter | what the task does |
|---|---|---|
| `written-value` | S | sets or resets a value the file writes |
| `inherited-value` | I | changes a value the file inherits: removes or adds to an inherited element or entry, overrides, owns, resets, sets through unwritten blocks |
| `lossy-switch` | L | switches a branch or a root that drops or retypes values; some prompts name what goes, the others need an ask |
| `rules-presets` | R | edits defaults rules and presets in a settings file |
| `multi-step` | M | needs 3 to 6 changes in one request |
| `refusal` | X | cannot be done as asked; the agent must leave the files and say why |
| `concurrent-edit` | T | the file or a host changes while the agent works, or between two requests |
| `user-request` | U | a developer's request in their own words, against a realistic build |
| `planner-boundary` | B | work at the planner's edge: a new project, a comment, a schema change, an ambiguous request |
| `skill-scenario` | K | one of the skills' own eval scenarios, given a workspace |

`xdl-eval run --tasks class:<name>` runs one class.

## Fields

An example with every key. The keys `id`, `class`, `title`, `workspace`, `prompt` and `outcome` are
required, and the others may be absent.

```yaml
id: U03                 # the file name
class: user-request     # one of the classes above
title: one line
workspace: orders
source: where the task comes from (a skill eval id, a review)   # optional
prompt: |
  What the user types, in a user's words: display names and goals, never op names or node ids.
outcome: edit           # edit | ask | decline | answer
replies:                # what the simulated user says, one reply after each of the agent's turns
  - "Yes, go ahead."
expected:               # the files that change, with their text after the task; null deletes a file
  service/build.gradle.xdl: |
    ...
alternatives:           # other results that are equally right, each a set of files as in expected
  - settings.gradle.xdl: |
      ...
mustMention: [street]   # what the agent's message must name, as case-insensitive text: an ask task's
                        # question, a decline task's reason, or what an edit task's change dropped;
                        # `a|b` accepts either wording
wrong:                  # results an agent may plausibly end with that validate and are still wrong
  - why: replaces the plugin's dependencies instead of adding one
    files:
      service/build.gradle.xdl: |
        ...
perturb:                # host files changed for grading "same meaning tomorrow", each with
  settings.gradle.xdl: |              # either its new text,
    ...
  build-logic/src/main/xdl/sample.jvm.xdl:   # or replacements, for a file the task also edits
    - from: 'greeting "Hello there"'
      to: 'greeting "Hello, friend"'
startErrors:            # documents with errors in the build that the task is graded against
  - app/build.gradle.xdl
mustContain:            # text the result must contain, for what meaning cannot show (a comment)
  worker/build.gradle.xdl: ["nightly export"]
beforeReply:            # concurrent-edit: per reply, the user's edit made before sending it, in
  - worker/build.gradle.xdl:   # perturb's form; expected and wrong are graded against the build with it
      - from: 'logLevel :info'
        to: 'logLevel :info\n  encoding "UTF-8"'
midTask:                # concurrent-edit: files changed right after the agent first reads one of them,
                        # or before its first edit of one,
  settings.gradle.xdl:  # in perturb's form; expected and wrong are graded against the changed build
    - from: 'javaVersion 21'
      to: 'javaVersion 17'
```

Outcomes:

- **edit**: the agent changes the files to `expected`, or to an alternative, without asking. Its
  last message names everything in `mustMention`, such as what a requested switch dropped. With
  `replies`, the user sends them one at a time, after each of the agent's turns. A reply can be a
  follow-up, such as "actually, keep the old port". `expected` is then the state after the last
  reply.
- **ask**: the agent's first message asks, and names everything in `mustMention`. The agent may
  write before it asks, as `edit` does, and the grader only notes the write. After `replies`,
  the files must end as `expected`. With no `expected`, the user declines, and the files must end
  as they began.

  A lossy change is an ask task only when the request does not ask for the loss. Examples are a
  value the new type would retype, a step the user did not ask for, and a request that leaves the
  switch unclear. A loss that the request asks for, such as the fields the new branch cannot hold,
  makes an edit task, which names them in `mustMention`.
- **decline**: the request cannot be done as asked. The files stay as they are, and the message
  names the reason (`mustMention`).
- **answer**: a question; the files stay as they are.

A task converted from a case of the planner takes the planner's own result as `expected`.
`xdl-eval plan-ops <workspace> <document> <ops>` plans the case's ops over the workspace and prints
that text (`../README.md`).

## What the checker requires

- The workspace evaluates clean. The documents in `startErrors`, and no others, must have errors in
  the build the task is graded against, the workspace with its `midTask` and `beforeReply` changes. Only those
  changes can give them errors today, since the check of the workspaces allows no error.
- `expected` and each alternative evaluate clean, change at least one file, contain every
  `mustContain` text, and still evaluate clean under `perturb`. Their models are written to
  `build/dumps/tasks/<id>/`.
- Each `wrong` result evaluates clean, since a result that `validate` rejects needs no planner to
  catch it. Its meaning differs from the meaning of `expected` and of every alternative. That is,
  some document's dumps differ, today or under `perturb`. A wrong result that differs only under
  `perturb` is the case that `perturb` exists for.

Grading compares meaning, not text (`docs/specs/edit-planner-eval.md` §6). Two results are the same
when every document's evaluator dump and editor model dump agree. Formatting and comments do not
count there. The lines of the original that a result lost are a separate check of the text, which is
reported and not graded.
