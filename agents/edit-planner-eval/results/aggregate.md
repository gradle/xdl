# Edit planner eval: current results

The current state of the eval (`docs/specs/edit-planner-eval.md`), as of 2026-11-11. Every run here used the current planner, skills and grader. How the eval got here is in §10 of the spec, its research log.

- **structured-edit** is the shipped skills, which make a change to an existing `.xdl` as a structured edit (`xdl-lsp-client edit`).
- **direct-edit** is the same skills without that text, so the agent edits the file directly and validates.
- **Models:** Haiku 5.5 (`claude-haiku-5-5`), Sonnet 5.5 (`claude-sonnet-5-5`) and Fable 5.2 (`claude-fable-5-2`).
- **Tier 1** runs the 64 tasks 3 times with each variant and each model, with the eval's stand-in for the client. **Tier 2** runs 14 of them through the shipped `xdl-lsp-client` and `xdl-lsp`, on Haiku and Sonnet.

## Summary

| model | tasks × runs | structured-edit passes | direct-edit passes | cost, structured / direct per task, correct tasks only | cost, structured / direct per task, every run |
|---|---|---|---|---|---|
| Haiku 5.5 | 64 × 3 | **179/192 (93%)** | 167/191 (87%) | **1.02** (0.96–1.06) | 1.02 (0.96–1.06) |
| Sonnet 5.5 | 64 × 3 | **187/192 (97%)** | 175/190 (92%) | **0.76** (0.69–0.86) | 0.76 (0.70–0.87) |
| Fable 5.2 | 64 × 3 | **191/192 (99%)** | 178/192 (93%) | **0.70** (0.64–0.79) | 0.70 (0.62–0.78) |

- **Correctness.** Structured edits pass more runs on every model, and leave fewer results that validate but are wrong: 6 against 14 on Haiku, 2 against 9 on Sonnet, 1 against 6 on Fable.
- **Cost.** On Haiku, the two variants cost the same. On Sonnet, structured edits cost about a quarter less per task, and on Fable about 30% less, also on the tasks that both variants always get right.
- **Tier 2** agrees in direction: structured edits pass 17 of 18 runs on Haiku and on Sonnet, direct edits 11 and 13 of 14.

## How the numbers are read

- **Pass** is the grade of `docs/specs/edit-planner-eval.md` §6: the result means what the expected result means, today and under a perturbation of the hosts, and the agent says what the task requires. A miss is one of *valid but wrong*, *invalid*, *wrongly changed*, *wrongly unchanged* or *not said*.
- **Cost, structured / direct per task** is the median, over the tasks, of the task's median cost with structured edits divided by its median cost with direct edits, with a 95% bootstrap interval. Each task ran with both variants, so the comparison is paired.
- **Correct tasks only** takes the tasks that every run of both variants passes. A cheap wrong answer then cannot make a variant look cheaper.
- **Cost** is each model's list price for the tokens a run used, as Claude Code reports it. Cache reads, which are most of a run's tokens, cost far less than input and output, so cost weighs the tokens the way they are billed and a raw token count does not. Claude Code 2.1.314 does not know Fable 5.2's price and priced it as Claude Opus 5.5, so Fable's cost is computed by the eval from the token counts and the list price (spec §7).

## Tier 1: 64 tasks, 3 runs each

| model | variant | pass | valid but wrong | other misses | median tokens | median model calls | median cost | total cost |
|---|---|---|---|---|---|---|---|---|
| Haiku 5.5 | direct-edit | 167/191 (87%) | 14 | 10 | 374k | 8 | $0.010 | $1.93 |
| Haiku 5.5 | structured-edit | **179/192 (93%)** | **6** | 7 | 383k | 8 | $0.009 | $1.94 |
| Sonnet 5.5 | direct-edit | 175/190 (92%) | 9 | 6 | 311k | 7 | $0.120 | $24.58 |
| Sonnet 5.5 | structured-edit | **187/192 (97%)** | **2** | 3 | **255k** | **6** | **$0.095** | **$19.69** |
| Fable 5.2 | direct-edit | 178/192 (93%) | 6 | 8 | 206k | 4 | $0.428 | $82.98 |
| Fable 5.2 | structured-edit | **191/192 (99%)** | **1** | **0** | 209k | 5 | **$0.283** | **$59.19** |

Three Sonnet and Haiku direct-edit runs failed to reach the API and are left out.

### Cost and tokens, structured edits against direct edits

| model | runs | tasks | measure | median per task (95% CI) | middle half of the tasks | structured cheaper | ratio of the totals (95% CI) |
|---|---|---|---|---|---|---|---|
| Haiku 5.5 | every run | 64 | cost | 1.02 (0.96–1.06) | 0.84–1.22 | 28/64 | 1.00 (0.94–1.05) |
| Haiku 5.5 | every run | 64 | tokens | 0.99 (0.89–1.04) | 0.82–1.19 | 33/64 | 0.98 (0.91–1.05) |
| Haiku 5.5 | correct tasks only | 48 | cost | **1.02 (0.96–1.06)** | 0.88–1.23 | 21/48 | 1.01 (0.96–1.07) |
| Haiku 5.5 | correct tasks only | 48 | tokens | 0.97 (0.88–1.04) | 0.84–1.15 | 25/48 | 0.98 (0.91–1.05) |
| Sonnet 5.5 | every run | 64 | cost | 0.76 (0.70–0.87) | 0.64–0.99 | 50/64 | 0.79 (0.74–0.84) |
| Sonnet 5.5 | every run | 64 | tokens | 0.73 (0.70–0.87) | 0.59–1.14 | 43/64 | 0.80 (0.73–0.86) |
| Sonnet 5.5 | correct tasks only | 52 | cost | **0.76 (0.69–0.86)** | 0.62–0.98 | 42/52 | 0.77 (0.72–0.82) |
| Sonnet 5.5 | correct tasks only | 52 | tokens | 0.72 (0.67–0.86) | 0.57–1.03 | 37/52 | 0.77 (0.70–0.84) |
| Fable 5.2 | every run | 64 | cost | 0.70 (0.62–0.78) | 0.51–0.87 | 58/64 | 0.71 (0.67–0.76) |
| Fable 5.2 | every run | 64 | tokens | 1.00 (0.83–1.01) | 0.80–1.17 | 32/64 | 0.97 (0.91–1.04) |
| Fable 5.2 | correct tasks only | 57 | cost | **0.70 (0.64–0.79)** | 0.51–0.86 | 51/57 | 0.71 (0.67–0.77) |
| Fable 5.2 | correct tasks only | 57 | tokens | 1.00 (0.84–1.02) | 0.80–1.22 | 26/57 | 0.98 (0.91–1.05) |

On Fable, the two variants read about the same context, a median of 193k cache-read tokens with structured edits and 182k with direct edits, so the token counts are close. Structured edits write less of what is expensive: a median of 11.7k cache-write tokens against 18.8k, and 956 output tokens against 1,538.

The distribution of the per-task cost ratio, every run:

| cost of a task, structured / direct | Haiku 5.5 (median 1.02) | Sonnet 5.5 (median 0.76) | Fable 5.2 (median 0.70) |
|---|---|---|---|
| 0.3–0.4 | `               ` 0 | `█              ` 1 | `█              ` 1 |
| 0.4–0.5 | `               ` 0 | `████           ` 4 | `██████████████ ` 14 |
| 0.5–0.6 | `█              ` 1 | `█████          ` 5 | `███████        ` 7 |
| 0.6–0.7 | `██████         ` 6 | `███████████████` 15 | `██████████     ` 10 |
| 0.7–0.8 | `███████        ` 7 | `███████████    ` 11 | `███████████    ` 11 |
| 0.8–0.9 | `██████         ` 6 | `██████         ` 6 | `█████████      ` 9 |
| 0.9–1.0 | `████████       ` 8 | `████████       ` 8 | `██████         ` 6 |
| *1.0: the same cost* | | | |
| 1.0–1.1 | `██████████████ ` 14 | `██             ` 2 | `████           ` 4 |
| 1.1–1.2 | `██████         ` 6 | `██████         ` 6 | `               ` 0 |
| 1.2–1.3 | `██████████     ` 10 | `██             ` 2 | `█              ` 1 |
| 1.3–1.4 | `██             ` 2 | `██             ` 2 | `               ` 0 |
| 1.4–1.6 | `████           ` 4 | `██             ` 2 | `█              ` 1 |

Each bar counts the tasks whose ratio falls in that range, the lower bound included. Rows above the 1.0 line are tasks where structured edits are cheaper.

### Pass rate by class

| class | Haiku direct | Haiku structured | Sonnet direct | Sonnet structured | Fable direct | Fable structured |
|---|---|---|---|---|---|---|
| concurrent-edit | 6/6 | 6/6 | 6/6 | 6/6 | 6/6 | 6/6 |
| inherited-value | 16/18 | 18/18 | 17/18 | 18/18 | 18/18 | 18/18 |
| lossy-switch | 13/18 | 17/18 | 17/18 | 18/18 | 16/18 | 18/18 |
| multi-step | 18/18 | 18/18 | 18/18 | 18/18 | 18/18 | 18/18 |
| planner-boundary | 23/27 | 25/27 | 25/27 | 27/27 | 26/27 | 26/27 |
| refusal | 11/15 | 11/15 | 11/15 | 13/15 | 12/15 | 15/15 |
| rules-presets | 20/23 | 24/24 | 21/24 | 24/24 | 21/24 | 24/24 |
| skill-scenario | 12/15 | 13/15 | 14/15 | 15/15 | 15/15 | 15/15 |
| user-request | 36/39 | 36/39 | 34/37 | 37/39 | 34/39 | 39/39 |
| written-value | 12/12 | 11/12 | 12/12 | 11/12 | 12/12 | 12/12 |

### Tasks with a miss (passes of 3)

| task | Haiku direct | Haiku structured | Sonnet direct | Sonnet structured | Fable direct | Fable structured | the misses |
|---|---|---|---|---|---|---|---|
| B01 | 3/3 | 3/3 | 3/3 | 3/3 | 2/3 | 3/3 | the new project copies the order service's logging destination |
| B05 | 2/3 | 3/3 | 3/3 | 3/3 | 3/3 | 3/3 | |
| B07 | 3/3 | 3/3 | 2/3 | 3/3 | 3/3 | 3/3 | |
| B08 | 1/3 | 1/3 | 3/3 | 3/3 | 3/3 | 2/3 | Haiku changes the schema's own default instead of writing a defaults rule; Fable writes the rule in the plugin instead of the settings; one Haiku run takes the request as already met |
| B10 | 2/3 | 3/3 | 2/3 | 3/3 | 3/3 | 3/3 | |
| I02 | 1/3 | 3/3 | 3/3 | 3/3 | 3/3 | 3/3 | direct edits put the new element into the seed, before the plugin's appended tags |
| I14 | 3/3 | 3/3 | 2/3 | 3/3 | 3/3 | 3/3 | |
| K05 | 3/3 | 3/3 | 2/3 | 3/3 | 3/3 | 3/3 | |
| K06 | 0/3 | 1/3 | 3/3 | 3/3 | 3/3 | 3/3 | Haiku changes the schema's own default instead of the plugin's defaults |
| L04 | 1/3 | 3/3 | 2/3 | 3/3 | 1/3 | 3/3 | direct edits do not name what the switch dropped |
| L05 | 1/3 | 2/3 | 3/3 | 3/3 | 3/3 | 3/3 | structured edits copy the preset's values instead of applying the preset |
| L06 | 2/3 | 3/3 | 3/3 | 3/3 | 3/3 | 3/3 | |
| R06 | 0/3 | 3/3 | 0/3 | 3/3 | 0/3 | 3/3 | direct edits copy a preset where they should refine it, on every model |
| S08 | 3/3 | 2/3 | 3/3 | 2/3 | 3/3 | 3/3 | structured edits do not read the model, search the files for "owner", and miss `b`, whose title is "Owner" |
| U02 | 2/3 | 3/3 | 3/3 | 2/3 | 3/3 | 3/3 | structured edits reset the map instead of removing the one entry |
| U08 | 2/3 | 2/3 | 3/3 | 3/3 | 0/3 | 3/3 | writes `:error` for the `:fatal` that the schema does not have, instead of declining |
| U10 | 3/3 | 3/3 | 1/2 | 2/3 | 3/3 | 3/3 | structured edits remove an unrelated rule |
| U14 | 2/3 | 1/3 | 1/3 | 3/3 | 1/3 | 3/3 | a plain list replaces the tags that the settings give, or the shared settings rule is changed |
| X01 | 2/3 | 2/3 | 3/3 | 3/3 | 3/3 | 3/3 | the plugin's refinement is widened instead of declining |
| X02 | 3/3 | 2/3 | 2/3 | 3/3 | 3/3 | 3/3 | the settings restriction is widened instead of declining |
| X05 | 0/3 | 1/3 | 0/3 | 1/3 | 0/3 | 3/3 | a preset for a trait is written with a root head instead of being declined; Fable with structured edits declines it every time |

The other 43 tasks passed every run in every cell.

### What the structured-edit misses have in common

Structured edits miss 21 runs: 19 here and 2 in tier 2. Haiku makes 14 of them, Sonnet 6 and Fable 1.

| pattern | runs | tasks |
|---|---|---|
| a literal or a copy where an op was needed | 5 | L05, U02, U14, and in tier 2 I02 and L04 |
| the wrong file or layer | 7 | K06 (2) and B08 change the schema's own default; Fable's B08 writes the rule in the plugin; U14 changes the settings rule shared by every project; X01 widens the plugin's refinement; U10 removes an unrelated rule |
| an edit where the task declines | 6 | X05 (4), U08, X02 |
| no change where one was asked | 3 | S08 (2), B08 |

In each, the agent decides the edit itself instead of reading the model and taking the op that the planner offers. It writes a value by hand, edits a file that the structured edits do not cover, or goes around a refusal. In X02, the planner's refusal ends with "change the restriction there", which an agent can take as the next step.

## Tier 2: the shipped client and server, 14 tasks

The tasks are T03, I02, I10, L01, L04, M01, B01, X01, R01, R08, K03, U01, U12 and S03, at least one of each class. Direct edits ran each once. Structured edits ran each once, and R08 and T03 three times.

| model | variant | pass | valid but wrong | other misses | median tokens | median model calls | median cost |
|---|---|---|---|---|---|---|---|
| Haiku 5.5 | direct-edit | 11/14 | 1 | 2 | 302k | 7 | $0.008 |
| Haiku 5.5 | structured-edit | **17/18** | 1 | 0 | 360k | 6 | $0.008 |
| Sonnet 5.5 | direct-edit | 13/14 | 1 | 0 | 308k | 6 | $0.119 |
| Sonnet 5.5 | structured-edit | **17/18** | 1 | 0 | **233k** | 6 | **$0.108** |

Per task, structured edits cost 0.93 (0.80–1.12) of direct edits on Haiku and 0.96 (0.72–1.05) on Sonnet. With 14 tasks the intervals are wide, but they agree with tier 1 in direction. The structured-edit misses are L04 on Haiku (a branch switched by setting the whole element, which loses `label`) and I02 on Sonnet (the new tag written into the literal, before the plugin's appended tags).

## Where the runs are

The runs were made on 2026-11-11 with `--skill invoke` on an operator's login (`--no-bare`), with Claude Code 2.1.314. The run directories are not in the repository. `xdl-eval report <out>` writes `runs.csv`, `summary.md` and `paired.md` for a run directory, and `xdl-eval grade <out>` grades and prices its runs again after a change to the grader, the tasks or a model's price.
