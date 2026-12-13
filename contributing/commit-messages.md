# Commit messages

Each commit message is written by the [seven rules of Chris Beams](https://cbea.ms/git-commit/#seven-rules), with one
change for this repository. The subject starts with a prefix `type(scope): `, such as `fix(lsp): `, `feat(eval): ` or
`docs: `, and the description after it starts in lowercase. Rule 3 is replaced by the prefix.

1. Separate the subject from the body with a blank line. Everything up to the first blank line is read as the title by
   Git tools.
2. Limit the subject line to 50 characters, the prefix included. This is a rule of thumb, and 72 characters is the
   limit.
3. ~~Capitalize the subject line~~. This rule is replaced by the lowercase description after the prefix.
4. Do not end the subject line with a period.
5. Use the imperative mood in the subject line. Without its prefix, the subject reads as the end of the sentence "If
   applied, this commit will ⟨description⟩".
6. Wrap the body at 72 characters. This is a hard limit, so that room is left for the indentation of Git under 80
   columns.
7. Use the body to explain what and why, not how. How is seen in the diff. The intent, the constraint behind the shape
   and the alternatives that were turned down are given in the message.

## Sign-off

Each commit of a pull request is signed off, to agree to the terms of the
[Developer Certificate of Origin](https://developercertificate.org/). A sign-off is a last line `Signed-off-by: Name
<email>` in the commit message, with the email of the author of the commit. `git commit --signoff` adds it. The check
`DCO` of a pull request fails when a commit has no sign-off. The [DCO app](https://github.com/apps/dco) runs the check,
with the configuration in `.github/dco.yml`.

A commit by a member of the `gradle` organization on GitHub needs no sign-off when GitHub shows its signature as
verified. Merge commits and commits by bots are not checked.

To sign off the commits of a pull request that is open:

```bash
git commit --amend --signoff        # the last commit
git rebase --signoff origin/main    # every commit of the branch
git push --force-with-lease
```
