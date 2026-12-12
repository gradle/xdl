#!/usr/bin/env python3
"""The isolated, repeatable behavior-eval runner of the skill `xdl-authoring`.

For each eval of the skill's `evals/evals.json`, `run_one` makes a workspace outside the
repository. It installs the skill there without its `evals/`, which hold the expected
answers, and copies in the eval's `files`. It runs `claude -p` in the workspace, so that
Claude Code loads no `CLAUDE.md` of the repository, and a file that the agent writes by a
relative path stays in the workspace. A second `claude -p`, in an empty directory, grades
the answer against each of the eval's `expectations`, as `{text, passed, evidence}`.

The harness runs the local `claude` CLI, which needs no API key. `load_evals` stops the run,
as a harness error, at an eval that carries `tooling` or `fixture`.

Deliberate: this script is a reduced copy of the full harness,
`platforms/dsl/xdl-skills/src/evals/evals-harness/run_evals.py`, and not a module that both
import. The full harness reads the plugin `xdl-lang` from any directory that its
`--xdl-lang` names, and the plugin holds no code of the harness. This copy installs and runs
only `xdl-authoring`, with no `--xdl-lang`, no tooling and no fixture build.

    python3 run_evals.py --skill xdl-authoring
    python3 run_evals.py --skill xdl-authoring --eval-id 4 --keep
"""
import argparse, json, os, random, re, shutil, subprocess, sys, tempfile, time, concurrent.futures as cf
from pathlib import Path

HERE = Path(__file__).resolve().parent
SKILLS_ROOT = HERE.parent
MODEL = os.environ.get("EVAL_MODEL", "claude-opus-4-8")

SKILL_DIRS = {
    "xdl-authoring": SKILLS_ROOT / "xdl-lang/skills/xdl-authoring",
}


# claude -p surfaces Anthropic server-side throttling (429/overload — "not your usage limit") as an
# error STRING, often on exit 0, so it masquerades as an answer. It is transient infra, not a result.
RATE_LIMIT_RE = re.compile(r"rate.?limit|temporarily limiting|overloaded|\b429\b|\b529\b", re.I)


def _rate_limited(*texts):
    return any(t and RATE_LIMIT_RE.search(t) for t in texts)


NOT_GRADED = ("timeout", "error", "ratelimited")   # statuses excluded from scoring (transient infra)


def claude(prompt, cwd, timeout, skip_perms=False, retries=6):
    cmd = ["claude", "-p", prompt, "--model", MODEL]
    if skip_perms:
        cmd.append("--dangerously-skip-permissions")
    env = {k: v for k, v in os.environ.items() if k != "CLAUDECODE"}
    delay = 5.0
    for attempt in range(retries + 1):
        try:
            p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, cwd=cwd, env=env)
        except subprocess.TimeoutExpired:
            return "__TIMEOUT__"
        except Exception as e:
            return f"__ERROR__ {type(e).__name__}: {e}"
        out = p.stdout.strip()
        if _rate_limited(out, p.stderr):
            if attempt < retries:
                time.sleep(delay + random.uniform(0, delay / 2))   # exponential backoff + jitter
                delay = min(delay * 2, 90)
                continue
            return "__RATELIMIT__"
        return out


def install_skills(ws):
    dst = ws / ".claude" / "skills"
    dst.mkdir(parents=True)
    for name, d in SKILL_DIRS.items():
        shutil.copytree(d, dst / name, ignore=shutil.ignore_patterns("evals"))


def seed_files(ws, ev, skill_dir):
    seeded = []
    for rel in ev.get("files", []):
        src = (skill_dir / rel)
        if src.exists():
            shutil.copy2(src, ws / src.name)
            seeded.append(src.name)
    return seeded


AGENT_PREAMBLE = (
    "You are in a fresh working directory for an XDL task. The XDL skill "
    "(xdl-authoring) is installed — use it where it fits. "
    "{files}Answer the request fully as you would for a real user.\n\n"
)

# Appended with --nudge: mirrors how the skills are *designed* to be used (SKILL.md routes
# to reference/*.md on demand). The A/B vs no-nudge separates "agent under-disclosed the
# reference" from "the guidance isn't there / the expectation is too granular".
NUDGE = ("Before answering, consult the relevant skill's SKILL.md and load the reference files "
         "under its reference/ that it points to for this topic; base your answer on them. ")

GRADER = """You are grading whether an assistant's answer satisfies a list of expectations for a task.

TASK GIVEN TO THE ASSISTANT:
{task}

THE ASSISTANT'S ANSWER:
\"\"\"{answer}\"\"\"

EXPECTATIONS (grade each independently):
{expectations}

For each expectation decide if the answer satisfies it. Be strict but fair: judge only what the
answer actually says, not what it could have meant. Output ONLY a JSON object, no prose:
{{"results": [{{"text": "<the expectation verbatim>", "passed": true|false, "evidence": "<short quote or paraphrase from the answer, or why it fails>"}}]}}"""


def grade(task, answer, expectations, grader_cwd):
    numbered = "\n".join(f"{i+1}. {e}" for i, e in enumerate(expectations))
    out = claude(GRADER.format(task=task, answer=answer, expectations=numbered),
                 cwd=grader_cwd, timeout=180)
    if out in ("__RATELIMIT__", "__TIMEOUT__") or out.startswith("__ERROR__"):
        return None, out            # grader itself failed on transient infra
    m = re.search(r"\{.*\}", out, re.S)
    if not m:
        return None, f"unparseable: {out[:200]}"
    try:
        return json.loads(m.group(0))["results"], None
    except Exception as e:
        return None, f"parse {type(e).__name__}: {out[:200]}"


def run_one(ev, skill_dir, grader_cwd, keep, agent_timeout, nudge=False):
    ws = Path(tempfile.mkdtemp(prefix=f"xdl-eval-{ev['id']}-"))
    try:
        install_skills(ws)
        seeded = seed_files(ws, ev, skill_dir)
        files_note = (f"The working directory contains: {', '.join(seeded)}. " if seeded else "")
        prompt = AGENT_PREAMBLE.format(files=files_note) + (NUDGE if nudge else "")
        prompt += ev["prompt"]
        answer = claude(prompt, cwd=ws, timeout=agent_timeout, skip_perms=True)
        total = len(ev["expectations"])
        base = {"id": ev["id"], "answer": answer, "total": total,
                "workspace": str(ws) if keep else None}
        # Transient infra (timeout / rate-limit / subprocess error) is NOT a skill result — don't grade.
        bad = {"__TIMEOUT__": "timeout", "__RATELIMIT__": "ratelimited"}.get(answer) \
            or ("error" if answer.startswith("__ERROR__") else None)
        if bad:
            return {**base, "results": None, "grader_error": None, "passed": 0, "status": bad}
        results, gerr = grade(ev["prompt"], answer, ev["expectations"], grader_cwd)
        if results is None:   # grader failed (rate-limit / unparseable) — infra, not a 0-score result
            return {**base, "results": None, "grader_error": gerr, "passed": 0,
                    "status": "ratelimited" if gerr == "__RATELIMIT__" else "error"}
        passed = sum(1 for r in results if r.get("passed"))
        return {**base, "results": results, "grader_error": gerr, "passed": passed, "status": "graded"}
    finally:
        if not keep:
            shutil.rmtree(ws, ignore_errors=True)


def load_evals(skill):
    evals = json.loads((SKILL_DIRS[skill] / "evals" / "evals.json").read_text())["evals"]
    unsupported = [e["id"] for e in evals if "tooling" in e or "fixture" in e]
    if unsupported:
        sys.exit(f"run_evals: {skill} evals {unsupported} carry `tooling` or `fixture`, which this harness "
                 f"does not provision (harness error)")
    return evals


def run_skill(skill, args, grader_cwd):
    skill_dir = SKILL_DIRS[skill]
    evals = load_evals(skill)
    if args.eval_id is not None:
        evals = [e for e in evals if e["id"] == args.eval_id]
        if not evals:
            print(f"\nSkill {skill}: no eval id {args.eval_id}")
            return {"evals": 0, "graded": 0, "bad": 0}

    out_rows = []
    with cf.ThreadPoolExecutor(max_workers=args.jobs) as ex:
        futs = {ex.submit(run_one, ev, skill_dir, grader_cwd, args.keep, args.agent_timeout, args.nudge): ev
                for ev in evals}
        for fut in cf.as_completed(futs):
            out_rows.append(fut.result())

    out_rows.sort(key=lambda r: r["id"])
    graded = [r for r in out_rows if r.get("status") == "graded"]
    bad = [r for r in out_rows if r.get("status") in NOT_GRADED]
    tot_p = sum(r["passed"] for r in graded)
    tot_t = sum(r["total"] for r in graded)
    print(f"\nSkill {skill} · model {MODEL} · {len(out_rows)} evals\n")
    for r in out_rows:
        if r.get("status") in NOT_GRADED:
            print(f"  ! eval {r['id']:>2}: {r['status'].upper()} (not graded)")
            continue
        mark = "✓" if r["passed"] == r["total"] else ("~" if r["passed"] else "✗")
        print(f"  {mark} eval {r['id']:>2}: {r['passed']}/{r['total']} expectations")
        if r["grader_error"]:
            print(f"        grader_error: {r['grader_error']}")
        for res in (r["results"] or []):
            if not res.get("passed"):
                print(f"        FAIL: {res.get('text','')[:90]}")
                print(f"              → {res.get('evidence','')[:120]}")
        if r["workspace"]:
            print(f"        workspace: {r['workspace']}")
    out = Path(tempfile.gettempdir()) / f"xdl_evals_{skill}.json"
    out.write_text(json.dumps(out_rows, indent=2, ensure_ascii=False))
    fully = sum(1 for r in graded if r["passed"] == r["total"])
    extra = f" · {len(bad)} not graded (timeout/error)" if bad else ""
    print(f"\n  {fully}/{len(graded)} graded evals fully passed · {tot_p}/{tot_t} expectations{extra} · detail: {out}")
    return {"evals": len(out_rows), "graded": len(graded), "bad": len(bad)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--skill", required=True, choices=list(SKILL_DIRS) + ["all"])
    ap.add_argument("--eval-id", type=int, default=None, help="run a single eval by id (single --skill only)")
    ap.add_argument("--jobs", type=int, default=2, help="parallel evals (keep low to avoid API throttling)")
    ap.add_argument("--agent-timeout", type=int, default=300)
    ap.add_argument("--keep", action="store_true", help="keep workspaces for inspection")
    ap.add_argument("--nudge", action="store_true",
                    help="tell the agent to consult SKILL.md + load its references first")
    args = ap.parse_args()

    # Harness-error preflight: the whole harness drives the `claude` CLI.
    if shutil.which("claude") is None:
        sys.exit("run_evals: `claude` CLI not on PATH — cannot run behavior evals (harness error)")

    skills = list(SKILL_DIRS) if args.skill == "all" else [args.skill]
    if args.eval_id is not None and len(skills) > 1:
        sys.exit("run_evals: --eval-id requires a single --skill (not 'all')")

    grader_cwd = tempfile.mkdtemp(prefix="xdl-grader-")  # bare dir: grader sees only the answer text
    totals = {"evals": 0, "graded": 0, "bad": 0}
    try:
        for s in skills:
            c = run_skill(s, args, grader_cwd)
            for k in totals:
                totals[k] += c[k]
    finally:
        shutil.rmtree(grader_cwd, ignore_errors=True)

    # Exit non-zero on HARNESS errors only, never on eval scores: if nothing graded despite having
    # evals, something is systemically wrong (auth, broken skill install, every run timing out).
    if totals["evals"] > 0 and totals["graded"] == 0:
        sys.exit(f"run_evals: 0/{totals['evals']} evals graded — harness/auth failure, not a skill result")
    tail = f" · {totals['bad']} not graded" if totals["bad"] else ""
    print(f"\n== {totals['graded']}/{totals['evals']} evals graded across {len(skills)} skill(s){tail} ==")


if __name__ == "__main__":
    main()
