# CLAUDE.md

XDL is a configuration framework in two languages, a schema language (`.xdls`) and a configuration language (`.xdl`).

Read `CONTRIBUTING.md` first, and work by it. Always read the README of each module that the task changes, and
`contributing/commit-messages.md` before a commit. Read each other document that `CONTRIBUTING.md` links when its topic
comes up, such as the root `README.md` before a change of the semantics of a language. The comment guide is read by
the review subagent of "Code comments".

## This file

- This file holds only instructions for agents, and the pointers that serve them.
- No other file points at this file.
- A fact that a person needs too goes in `CONTRIBUTING.md`, or in a document that it links, and not here.

## Code comments

A change gets its comments in two steps: the implementation, then a review of its comments against
`contributing/code-comments.md`.

1. While implementing, write no new comment. Adjust an existing comment only where the change makes
   it false: a statement the code no longer meets, a name or a pointer that no longer resolves. Do
   not restyle a comment the change does not make false.
2. When the change is done and its tests pass, and before committing, run a subagent that reviews
   the comments of the change, with this brief:

   > Review the comments of the change in `<the diff command, such as git diff main...HEAD>`
   > against `contributing/code-comments.md`. Read the guide completely first. In every file the
   > change touches:
   > - check each comment the change added or adjusted, and each comment near a changed line, against
   >   the code: correct a false or stale statement;
   > - write the comments that the guide requires for the new code, and only those: the doc comment of
   >   a declaration, a `Deliberate:` for a choice whose rejected alternative a reader would try, a
   >   `TODO` for a known defect or missing work that the change leaves;
   > - bring every comment of the change to the guide's rules.
   > Change comment lines only, and keep the code byte for byte. A fact that has its home in a spec or
   > a README is pointed at, not restated; a spec or README that the change makes false is reported,
   > not edited. Report each comment written or changed, and anything you left with its reason.

   Then commit the reviewed result.

This file is not written in the style of a comment. Do not take its form as a model for one.

## Commit messages

Before you write a commit message, read `contributing/commit-messages.md`, and follow it.

## Planning workflow

A milestone's plan is `./PLAN.md` at the root while the milestone is in progress, and is ephemeral. The design that it
settles goes into the specs under `docs/specs/`, which stay.

`PLAN.md` is neither committed nor ignored by git. So:

- tell the user that `PLAN.md` is not committed unless they ask for it explicitly, and that it is never merged;
- if `PLAN.md` is in a commit, warn the user before you open a pull request that would push it;
- if `PLAN.md` has been pushed, warn the user again;
- in the review of a pull request, reject a `PLAN.md` before it is merged.
