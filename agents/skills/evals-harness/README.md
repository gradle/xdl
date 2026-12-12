# Behavior-eval harness for the XDL skill

Runs the `evals/evals.json` cases of `xdl-authoring`, the skill of the plugin `xdl-lang`, and grades
the answers against their `expectations`. It fixes two problems with the earlier ad-hoc runs:

1. **Isolation.** The old runs happened inside the repo, so the test agent could read the repo's
   `CLAUDE.md` (which gives away answers), and file-creating evals changed committed files under
   `evals/files/`. This harness runs every eval in a temporary directory outside the repo. The agent
   sees only the installed skill and the files the eval provides, and anything it writes stays in that
   directory.
2. **Grading.** The old runs were graded by hand and scored too high. Here a second, separate
   `claude -p` call grades each expectation and returns `{text, passed, evidence}`.

This is XDL's copy of the harness. It installs `xdl-authoring` alone, so its scores do not compare
with the runs of the full copy, `platforms/dsl/xdl-skills/src/evals/evals-harness/` of
gradle/gradle, which installs the two Gradle skills beside it and also provisions the XDL tools, a
Gradle distribution and the fixture builds that some evals of the Gradle skills need.

## Usage

```bash
python3 run_evals.py --skill xdl-authoring                             # every eval
python3 run_evals.py --skill xdl-authoring --eval-id 4                 # one eval
python3 run_evals.py --skill xdl-authoring --jobs 4 --keep             # keep the workspaces
EVAL_MODEL=claude-sonnet-5 python3 run_evals.py --skill xdl-authoring  # use a different model
```

`--skill all` runs the same evals as `--skill xdl-authoring`. Needs the `claude` CLI on PATH; no API
key. Per-eval detail is written to `$TMPDIR/xdl_evals_xdl-authoring.json`.

The exit code reports harness errors only: non-zero if `claude` is not on PATH, if an eval carries
`tooling` or `fixture` (below), or if no eval could be graded at all (for example, the API throttled
every call). It is exit 0 whatever the scores, because the scores vary between runs. This lets a
Gradle task run it without failing the build on a low score.

### --nudge

`--nudge` tells the agent to read the skill's reference files before answering. Compare a normal run
with a `--nudge` run to find out why an eval failed:
- If `--nudge` fixes it, the fact is in the reference but the agent did not read it on its own. The
  fix is to move that fact into SKILL.md.
- If `--nudge` does not fix it, the reference is missing the fact, or the expectation is too strict.

### Running from Gradle

`:agent-skills-tests` has a manual task. It is **not** part of `check`, because it calls `claude` and
costs time and usage:

```bash
./gradlew :agent-skills-tests:skillEvals      # behavior, and the edit planner eval with an API key
./gradlew :agent-skills-tests:behaviorEvals
```

`claude` and `python3` must be on the Gradle daemon's PATH.

## What one run does

1. Make a temporary workspace outside the repo.
2. Copy the skill into `<ws>/.claude/skills/`, but not its `evals/` folder, so the agent cannot see
   the expected answers.
3. Copy the eval's `files` into the workspace.
4. Run `claude -p` with the workspace as the working directory. The skill loads the way it would in a
   real session, and any files the agent writes stay in the workspace.
5. Grade the answer with a second `claude -p` call in an empty directory, so the grader sees only the
   answer text.
6. Delete the workspace (unless `--keep`).

## Evals that need the real tools

None of the evals of `xdl-authoring` needs the XDL tools, a Gradle distribution or a fixture build,
so this copy provisions none. An eval that carries `"tooling"` or `"fixture"` stops the run before
any call to `claude`, as a harness error. The full copy runs such evals; its README describes the two
keys.

## Reading the numbers

This harness grades more strictly than the earlier by-hand pass: an independent grader over a normal
(not coached) interaction, so pass rates are lower. That gap is useful — it shows where a skill's
guidance does not come through in a normal answer. Fix the SKILL.md or reference, not the grader.

`files` are copied by base name into the workspace root, so an eval cannot have a nested layout here.
