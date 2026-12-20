---
name: pr-comments-watch
description: "Shared step, not run on its own: after a push, check the PR again for review comments (about 10 minutes later, then less often) and prompt only when something new is waiting for an answer. Called by create-pr and address-github-pr-comments."
user-invocable: false
---

# PR Comments Watch (shared sub-skill)

**Command**: not user-invocable. Called by `/create-pr` (once the PR exists) and `/address-github-pr-comments` (at the end of every run).

## Why

A PR is a rally: we push, and Baz, the other AI reviewers and human reviewers send the ball back. Every comment that waits for an answer adds time before the PR merges, and nothing told the author that new comments had arrived. On recent PRs, Baz posts a median of 3 minutes after a push (79% within 10 minutes) while human reviewers take hours. So the first check runs 10 minutes after the push, and later checks catch the slower reviewers.

**No comment left behind**, and **no prompt when there is nothing to answer**: a check that cries wolf trains people to ignore it.

## What it does

Runs `pending_pr_comments.py watch` (the script's own subcommand, not the Unix `watch` tool) in the background. The script uses the same detector as `/address-github-pr-comments` Step 3, so the follow-up and the manual run never disagree about what is pending. It only reads from GitHub; it never posts, edits or resolves anything.

- **Schedule**: checks at 10 min, 30 min, 1 h, 2 h, 4 h and 8 h after the latest push, then every 8 h, up to 72 h after it.
- **A new push restarts the schedule**: the script reads the PR head every minute, so a new commit, push, force-push or rebase moves the clock back to "10 minutes after this push", whoever pushed and however.
- **Prompts only on something new**: it exits, and so prompts, only when a check finds a pending item it hasn't reported before. It records reported items in `.git/opik-pr-comments/` (shared by every worktree, never committed). Items already shown don't prompt again, but `/address-github-pr-comments` keeps listing them until they are answered.
- **Merged or closed PRs**: one more check 10 minutes after the PR is merged or closed, for the comments that arrive with the merge, then it stops if nothing new is pending. Comments posted later still show up the next time anyone runs `/address-github-pr-comments`, which works on merged PRs.
- **One watch per PR**: a second start while one runs is a no-op (`ALREADY_WATCHING`).

## Inputs

- `pr_number` (required): the PR the caller just pushed to or created.

## Steps

### 1. Check the environment

The watch needs a shell command that keeps running in the background and wakes the agent when it exits (Claude Code: Bash with `run_in_background`). Without one (for example in Cursor or Codex), skip the watch, tell the user in one line that follow-up checks need a background shell and that `/address-github-pr-comments` lists anything new when they run it, and return.

### 2. Start the watch

Run in the background:

```bash
python3 .agents/skills/address-github-pr-comments/scripts/pending_pr_comments.py watch --pr {pr_number}
```

`watch` is a subcommand of the script, not the Unix `watch(1)` tool: the schedule runs inside Python (standard library plus `gh`), so it works the same on macOS, Linux and Windows. On Windows, use `py -3` or `python` if `python3` isn't on `PATH`.

Don't wait on it. Tell the user in one line: "Watching PR #{pr_number}: I'll check for review comments 10 minutes after each push and speak up only when something new needs an answer."

If it prints `ALREADY_WATCHING` right away, say nothing more: the running watch already follows new pushes.

### 3. When the watch exits

The first output line says why it exited:

- **`STOPPED …`**: nothing new is pending (window ended, PR merged or closed, or the user turned checks off). **Don't prompt.** At most mention it in one line if the user is otherwise idle.
- **`ERROR …`** (on stderr, exit code 1): mention it in one line; don't retry in a loop.
- **`NEW …`**: something new is waiting. The first line counts new and pending items, names the authors and links the PR; one line per new item follows, with its category (inline comment, PR conversation comment, review body, QA radar finding), author, location and an excerpt. Show those lines, then tell the user how to address them. `/address-github-pr-comments` works on the current branch's PR, so first compare it with the watched PR:

  ```bash
  gh pr view --json number --jq .number            # the current branch's PR, if any
  gh pr view {pr_number} --json headRefName --jq .headRefName
  ```

  If they match, say: "To address them, type `/address-github-pr-comments`." If they don't (the user switched branches since the watch started), say: "To address them, switch to `{headRefName}`, then type `/address-github-pr-comments`." Only the user can start it: the skill sets `disable-model-invocation`, so the agent can't run it, and no option in the question below may offer to address the comments. Typing the command is the user's go-ahead, and the run restarts the watch when it finishes. Then ask with `AskUserQuestion`:
  1. **Keep watching**: start the watch again (Step 2). The items just shown won't prompt again; a new one will.
  2. **Stop watching this PR**: run `python3 .agents/skills/address-github-pr-comments/scripts/pending_pr_comments.py optout --pr {pr_number}`. Turn it back on with the same command and `optin` instead of `optout`.

If the user is in the middle of other work when the watch exits, finish the current step first, then ask.

## Limits

- The watch lives as long as the agent session that started it. Comments that arrive after the session ends are found by the next `/address-github-pr-comments` run.
- The detector's rules (which bots are noise, what counts as an answer) live in `pending_pr_comments.py` and its tests. Change them there, never in this file.

---

**End sub-skill**
