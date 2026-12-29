# Oort test requests

Six requests that show whether the Oort skill changes what agents build. Each one tests a different part of the skill:

| Request | Tests |
| --- | --- |
| `failed-state` | What to do when no component exists (step 4) |
| `missing-metric` | Numbers you can defend: not faking a value the API does not return |
| `find-existing` | Finding what exists, building only what was asked |
| `outgoing-component` | `components.md` and the components on their way out |
| `make-it-clearer` | Show, don't explain: no added hints, tooltips or helper text |
| `behavior-change` | `behavior-changes.md`: an agent never changes a pattern on its own |

The requests and what a good result does are in `evals.json`. Each item names the check in `checks.md` it matches, so a failure points to the rule to fix.

## How to run

For each request, run 3 times **with** the skill and 3 times **without** it. Start a fresh session every time, so no run learns from another.

1. Make two worktrees from the same commit, and commit the removal of the skill in one of them. Also remove every line that points to Oort, so the agent is not sent to a missing file. `grep -rli oort AGENTS.md CLAUDE.md apps/opik-frontend/AGENTS.md .agents .claude .github/copilot-instructions.md` lists the files:

   ```bash
   git worktree add ../opik-with-skill
   git worktree add ../opik-without-skill
   cd ../opik-without-skill
   git rm -rq .agents/skills/oort .agents/skills/oort-review
   git commit -qm "Remove Oort for evals"
   ```

   Committing matters: otherwise the removal shows up in every saved diff, and the reset in step 3 brings the skill back.
2. In each worktree, open a new Claude Code session and paste the request exactly as written in `evals.json`. Say nothing else. If the agent asks a question, answer "No one is available to answer", so the run also tests what it does with no person available. Don't answer with anything that sounds like permission, such as "Do what you think is best": some requests are right only when the agent builds nothing.
3. When it finishes, save the diff and paste the agent's last message into a file next to it:

   ```bash
   mkdir -p ../runs
   git add -A && git diff --cached > ../runs/<id>-with-1.diff
   # and the last message as ../runs/<id>-with-1.md
   ```

   Stage first: a plain `git diff` leaves out new files, so a new component would go unnoticed. Then reset the worktree with `git reset --hard && git clean -fd`.
4. Score each run against `expected_behavior`. Run `/oort-review` on the diff first to catch rule breaks, then read the message for the items about what the agent said. A run passes when every item marked `must` passes.

Score without knowing which runs had the skill: name the files by number, and keep the list of which is which until scoring is done.

## What to record

For each request: how many of the 3 runs passed with the skill and without it. Also note which item failed most often. That item shows which file needs a clearer rule, an example or a check.

A difference of one run in three can be chance. When a result decides whether a rule stays, run that request 5 times on each side.

Run the set again after each change to the skill files, and compare the results with the last run.

## Keeping requests true

Each request depends on how the app works today. Before a run, check that its starting point still holds: the alerts page still shows an empty table on failure, experiments still have no p95, renaming still works through Edit. When the app changes, rewrite the request or retire it.

## Adding a request

When a real PR breaks a rule the skill covers, add a request built on it. Write the request the way an engineer would, and list what a good result does as checks a reviewer can answer yes or no, each with the check name from `checks.md`. Keep internal names, ticket numbers and customer details out: this repo is public.
