---
name: oort-review
description: "Review a change to Opik's UI against the Oort design checks and report each failed check with file and line. Use before opening a PR that changes apps/opik-frontend, or when asked for a design or UX review of a PR or branch."
---

# Oort design review

Checks the lines a change adds to `apps/opik-frontend` against `.agents/skills/oort/checks.md`, and reports each failed check by name, with file and line. It reports; it does not change code unless the person asks.

**Input:** a PR number or URL, or nothing to review the current branch against `main`.

## Steps

### 1. Collect the added lines

Make a folder for this review and use its path wherever `<dir>` appears below, so two reviews running at once don't overwrite each other's files:

```bash
mktemp -d -t oort-review.XXXXXX
```

Get the diff. For a PR, check that `gh` is authenticated first, and stop if it is not.

```bash
# A PR
gh pr diff <number> > <dir>/oort.diff
gh pr view <number> --json title,body > <dir>/oort-pr.json

# The current branch, including new files that are not committed yet
git diff "$(git merge-base origin/main HEAD)" > <dir>/oort.diff
git ls-files --others --exclude-standard -- apps/opik-frontend/src | while read -r f; do git diff --no-index /dev/null "$f"; done >> <dir>/oort.diff
```

List the added lines with their file and line number, keeping only frontend source and leaving out `src/ui/`, tests and stories:

```bash
awk -f "$(git rev-parse --show-toplevel)/.agents/skills/oort-review/added-lines.awk" <dir>/oort.diff > <dir>/oort-added.txt
```

If `<dir>/oort-added.txt` is empty, reply "No UI changes to review" and stop.

### 2. Load the rules

Read `.agents/skills/oort/checks.md` in full. Open `glossary.md`, `components.md`, `tokens.md`, `avoid.md` or `behavior-changes.md` from the same folder only when a check you are applying points to it.

### 3. Run the automatic checks

Run each pattern from the "Automatic checks" section of `checks.md` on the added lines:

```bash
perl -ne 'print "$.:$_" if /<pattern>/' <dir>/oort-added.txt
```

Look at each hit before reporting it. Drop hits that are not what the check means, such as "Error" in a type name rather than in text a user sees.

### 4. Run the judgment checks

Read each changed file around its added lines, enough to see the whole component and its states. Read the PR description too: it holds the "Not in spec" list (not-in-spec) and the behavior change template (behavior-change).

For each judgment check that applies to what changed, decide pass, fail or unsure. Skip the checks that do not apply. Do not guess how the screen looks: if a check needs it seen running, such as dark theme or a narrow width, list it under "Not checked".

### 5. Report

Reply in this shape and nothing else:

```markdown
## Oort review: <PR title or branch>

<N> failed checks, <N> questions in <N> files.

| Check | Where | Problem | Fix |
| --- | --- | --- | --- |
| hex-color | `TracesPage.tsx:118` | `text-[#64748B]` on a row label | `text-muted-slate`, see `tokens.md` |
| unrequested-hint | `RuleDialog.tsx:42` | Info icon with a tooltip next to "Sampling rate", not in the design | Remove it, and propose a clearer label in the PR |

### Questions
- behavior-change `RuleDialog.tsx:60`: does closing on save change how this dialog worked before?

### Not checked
- Dark theme and narrow widths: need the running screen.
```

- Order the table by Must checks first, then Should, then by file.
- Report at most three hits per check in the table. Add "and N more" for the rest.
- Write the problem and the fix in one short line each. Name the fix from the file the check points to; do not invent one.
- If nothing failed, reply "No failed checks" and the "Not checked" list.

### 6. Post to the PR, if asked

Only for a PR, and only after the person has seen the report and said which findings to post. Post each approved finding as an inline comment on its line, the same way `/review-github-pr` posts comments, with the check name at the start. Never approve or request changes.

## Rules

- Review only added or changed lines. Code the change did not touch is out of scope.
- Do not change any file unless the person asks.
- When a check is unclear for this change, ask a question instead of reporting a failure.
- If you find a check that is wrong for this codebase, say so at the end of the report, so `checks.md` can be fixed.
