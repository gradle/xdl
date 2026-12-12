# Evaluating the XDL skill

There are two ways to check the skill `xdl-authoring` of the plugin `xdl-lang` in `agents/skills/`.
Both run the `claude` CLI, so they cost time and usage and give slightly different results each run;
you run these by hand. The plain consistency checks of the skill run as part of `check` (below).

| Check | What it tests | Where | How it runs |
|---|---|---|---|
| **Behavior** (`run_evals.py`) | answer quality of `xdl-authoring`, graded against `evals/evals.json` expectations | `evals-harness/` | `./gradlew :agent-skills-tests:behaviorEvals` (runs `claude`, manual) |
| **Edit planner** (`xdl-eval run`) | whether agents get `.xdl` edits right, and at what token cost, with and without the edit planner | `agents/edit-planner-eval/` | `./gradlew :edit-planner-eval:agentEvals` (runs `claude --bare`, needs an API key, manual); part of `skillEvals` when a key is given |

The Gradle skills, gradle/gradle's, under `platforms/dsl/xdl-skills/`, have evals of their own,
described in its `src/evals/EVALS.md`: the routing eval between the three skills, the full
behavior harness, which runs the evals of all three skills with all three installed, and the check
of the generated `trigger-eval.json`, that of `xdl-authoring` included. `agents/skills/` holds no routing check.

## Running the LLM evals

```bash
# behavior of xdl-authoring, and the edit planner eval when an API key is given:
./gradlew :agent-skills-tests:skillEvals
```

`skillEvals` (and its `behaviorEvals` part) is a **manual** lifecycle task, deliberately **NOT a
`check` dependency** — it makes many nested `claude` calls and the scores vary between runs
(neither measured in a recorded run). Exit is **non-zero on harness errors only** (claude not on
PATH, or nothing could be graded — e.g. sustained API throttling), never on eval scores, so it can't
flake a build. `claude` and `python3` must be on the Gradle daemon's PATH. The harness also runs
standalone (`python3 evals-harness/run_evals.py --skill xdl-authoring`) — see its README for flags
and the `--nudge` A/B.

Here `xdl-authoring` is evaluated alone, so its scores do not compare with those of the Gradle
side's full harness, where the two Gradle skills are installed beside it.

## What is and isn't auto-guarded

- **Guarded by `check`** (deterministic, in `:agent-skills-tests`): the gallery files
  (`GalleryValiditySpec`), the plugin manifests (`AgentPluginManifestSpec`), the diagnostics of the
  language server (`LspDiagnosticsSpec`) and the archive of the plugin that `:xdl-lang` publishes
  (`PluginArchiveSpec`).
- **NOT auto-guarded**: skill **answer quality** (behavior) — it only runs when you invoke
  `skillEvals`, because LLM-in-CI is expensive and non-deterministic. So a SKILL.md edit that
  worsens answers will pass `check`; run `skillEvals` after substantive skill changes.

## When editing

- Skill/behavior changes: measure, then change, then measure again. Run `run_evals.py` before and
  after any SKILL.md edit, and keep the change only if the score improves and nothing new breaks. Use
  the `--nudge` option to tell whether a failure is because the agent did not read the reference, or
  because the guidance is actually missing.
- The trigger queries of `xdl-authoring` live in the routing matrix of the Gradle side, with those of
  the two Gradle skills; its `EVALS.md` says how to edit them.
