---
name: address-github-pr-comments
description: "Fetch the GitHub PR for the current branch (open, merged or closed), list the review comments not yet addressed, and propose how to address or close each one."
disable-model-invocation: true
---

# Address GitHub PR Comments

## Overview

Given the current working branch (which must include an Opik ticket number), fetch the GitHub PR for this branch in `comet-ml/opik` (open, merged or closed — reviewers comment after merge too), collect comments/discussions that are not addressed yet, list them clearly, and propose how to address each one (or suggest closing when appropriate). Provide options to proceed with fixes or mark items as not needed.

- **Execution model**: Always runs from scratch. Each invocation re-checks `gh` authentication, re-validates the branch, re-detects the PR, and re-collects pending comments.

This workflow will:

- Validate branch name and extract the Opik ticket number
- Verify the GitHub CLI is authenticated (stop if not)
- Find the PR for the branch, in any state (stop if none)
- Fetch pending/unaddressed feedback across **three categories**: inline review comments, issue thread comments, and PR-level review bodies (including reviews with no inline comments), with `scripts/pending_pr_comments.py` deciding what is pending
- Summarize findings and propose solutions or next actions
- Ask for confirmation before proceeding with fixes, skipping, or replying
- Post replies on the PR using `gh api` (immediate for skips, deferred for fixes): threaded replies for inline comments, quote-replies on the issue thread for PR-level review bodies and issue thread comments
- Restart the follow-up checks (`pr-comments-watch`) so the next round of feedback is caught

---

## Inputs

- **None required**: Uses the current Git branch and workspace repository

---

## Steps

### 1. Preflight & Environment Check

- **Check GitHub CLI**: Run `gh auth status`.
  > If `gh` is missing or not logged in, respond with: "This command needs the GitHub CLI: install `gh` and run `gh auth login`, then retry."  
  > Stop here.
- **Check Git repository**: Verify we're in a Git repository
- **Check current branch**: Ensure we're not on `main`
- **Validate branch format**: Confirm branch follows pattern: `<username>/OPIK-<ticket-number>-<kebab-short-description>` and extract `OPIK-<number>`

---

### 2. Locate Existing PR

- **Search PRs**: Find the PR for the current branch in `comet-ml/opik` with `gh pr view "$(git rev-parse --abbrev-ref HEAD)" --json number,url,title,body,state`. Passing the branch name finds merged and closed PRs too, not only the open one.
- **If no PR exists**: Print: "No PR found for this branch." and stop
- **If PR exists**: Capture PR number, URL, title and state for later use
- **If the PR is merged or closed**: Say so, then continue. Comments posted after merge still deserve an answer. Code fixes can't land on the merged branch: propose them as a follow-up (a new branch and PR, or a ticket), and reply with that link instead of "Fixed in <sha>".

---

### 3. Collect Pending Comments

There are **three distinct categories** of feedback to collect — missing any one of them silently drops reviewer comments on the floor:

1. **Inline review comments** — code-line-anchored comments (`pulls/{N}/comments`)
2. **Issue thread comments** — general PR comments not tied to code (`issues/{N}/comments`)
3. **PR-level review bodies** — top-level review submissions with feedback in the review `body` (`pulls/{N}/reviews`), including reviews with **zero inline comments**

> **Why category 3 matters**: A reviewer can submit `state=CHANGES_REQUESTED` (or `COMMENTED`) with all their feedback in the review body and no inline comments. Such reviews do **not** appear in the GraphQL `reviewThreads` query (which only surfaces reviews containing inline comments) and they do **not** appear in `pulls/{N}/comments` or `issues/{N}/comments`. They are only visible via `pulls/{N}/reviews`. Past incident: PR #6507 had a `CHANGES_REQUESTED` review whose body asked us to investigate a regression; it was missed on re-runs of this skill because the body wasn't surfaced.

- **Run the detector**: `scripts/pending_pr_comments.py` (next to this file) is the single source of truth for what is pending. The follow-up checks after a push (`pr-comments-watch`) run the same code, so the two never disagree. Don't re-derive the rules by hand; if a rule is wrong, fix the script and its tests (`test_pending_pr_comments.py`).

  ```bash
  python3 .agents/skills/address-github-pr-comments/scripts/pending_pr_comments.py check --pr {pr_number} --json
  ```

  On Windows, run it with `py -3` or `python` if `python3` isn't on `PATH`; the script itself is portable (standard library plus `gh`).

  It reads all three sources with `gh api` (paginated, `per_page=100`) plus GraphQL `reviewThreads`, and returns each pending item with its `category`, `author`, `url`, an `excerpt`, and for inline items `path`, `line`, `outdated` and `thread_root_id` (the comment id to reply to). Fetch the full body of each item before proposing anything; the excerpt is for listing only.

- **What the detector counts as pending** (summary; the script and its tests are authoritative):
  - **Category 1 — inline threads**: unresolved threads where the last *substantive* comment isn't an answer from us. An answer is a reply carrying the `/address-github-pr-comments` marker, or any reply by the PR author that isn't a `/review-github-pr` review. Baz's "Commit <sha> **addressed** this comment" notes and its acknowledgements after our answer (replies that open with "Got it", "Understood" or "Thanks") don't reopen a thread; any other reply after our answer, from Baz or a human, is pushback and does. Outdated threads still count: the comment was never answered.
  - **Category 2 — issue thread comments**: comments from anyone but the PR author, unless a later reply quotes them (see Step 6) or the PR author replied with an `@mention` of the commenter.
  - **QA radar**: the latest `comet-ci-bot` "QA radar" comment, only when it reports failed flows (`### QA radar · ❌ …`). It has its own `qa-radar` category, so it is listed apart from review feedback.
  - **Category 3 — PR-level review bodies**: each reviewer's latest review only; non-empty body; `CHANGES_REQUESTED` or `COMMENTED`, whether or not the review also has inline comments (a body such as "also update the docs" exists only there); and no later quote-reply on the issue thread whose quote matches `normalize(<review body>)` from Step 6.
  - **Never pending**: CI and deploy bots (`github-actions`, `comet-ci-bot` apart from failed QA radar runs), the Baz PR summary header, Copilot answering our own requests, and anything already answered as above.
  - **AI-posted review comments count**: comments or reviews carrying `🤖 *Review posted via /review-github-pr*` are external review feedback even when posted from the PR author's account.

  - Group by file and topic for inline; group PR-level reviews under their reviewer
- **If none pending across all three categories**: Print: "No pending PR comments to address." and stop

---

### 4. Analyze and Propose Solutions

- **Categorize** comments (style, naming, missing types, logic bug, tests, docs, nit, question)
- **Propose** per-item actions:
  - Concrete code changes with short rationale
  - Clarifications when code is already correct
  - Mark as "not needed" candidates with justification (ask for confirmation)
- **QA radar findings**: open the linked run, say which flows failed, and propose reproducing them on the PR environment, fixing, or explaining why they are unrelated.
- **Format output** with a clear list:
  - Item id, file:line (if available), short quote of feedback, proposed action

---

### 5. Ask for Decisions and Next Steps

- **Prompt**: For each item, ask whether to:
  - **Apply fix**: Make the code change now (you will then make edits or create follow-up todos)
  - **Skip**: Mark as not needed with justification
  - **Reply on PR**: Post a threaded reply to the comment on GitHub
- **If user opts to fix**: Proceed with the proposed code changes or create follow-up todos. Track this comment for a deferred "Fixed" reply (see Step 6).
- **If user opts to skip**: Post an immediate "Skipping" reply on the PR thread with the rationale (see Step 6), then log it as "won't fix" decision.
- **If user opts to reply only**: Post a custom reply without making code changes.

---

### 6. Post Replies to PR

Replies are posted differently depending on the feedback category. Inline review comments use threaded replies via `in_reply_to`; PR-level review bodies, issue thread comments and QA radar findings (none of which have a thread to attach to) use a quote-reply on the issue thread.

#### Inline Review Comments — Threaded Reply

```bash
gh api repos/comet-ml/opik/pulls/{pr_number}/comments \
  -f body="<reply text>" \
  -F in_reply_to={comment_id}
```

#### PR-level Review and Issue Comment Replies — Quote Reply on Issue Thread

PR-level review bodies (Category 3), issue thread comments (Category 2) and QA radar findings have no thread to attach to (`in_reply_to` is not applicable). Acknowledge them by posting a **quote-reply** on the issue thread. The quoted body provides explicit linkage back to the review and makes the response visible in the conversation timeline; reviewer is notified via the standard PR-comment notification.

##### Quote-body normalization (shared rule)

Both quote generation here AND the addressed-check in the detector (`normalize()` and `extract_quote()` in `scripts/pending_pr_comments.py`) MUST use this exact same `normalize(body)` function — otherwise a long body's truncated quote on first run won't match the full body on a re-run and the skill will post duplicate "Fixed"/"Skipping" replies.

`normalize(body)`:

1. Trim leading/trailing whitespace from the whole body
2. Strip any leading `>` quote markers and one optional space (so previously quoted text inside the body doesn't double-prefix on re-quoting)
3. Collapse runs of internal whitespace to a single space within each line; preserve line breaks between lines
4. If the resulting string is longer than **280 characters**, truncate at 280 chars and append `…` (single Unicode horizontal ellipsis, U+2026)
5. Return the normalized string

For the **on-the-wire quote block** in the comment body, prefix each line of the normalized string with `>` (greater-than + single space). For the **addressed-check**, extract candidate quote blocks from existing issue-thread comments by stripping that same `>` prefix per line, then compare the resulting string to `normalize(<review body>)` — exact equality.

The 280-char limit is a hard contract, not a heuristic: changing it without updating both this rule and `QUOTE_LIMIT` in the script silently breaks idempotency for previously-addressed long reviews.

##### Reply template

```bash
gh api repos/comet-ml/opik/issues/{pr_number}/comments \
  -f body="$(cat <<'EOF'
> @<reviewer-login> wrote in their review (<review-state>):
>
<each line of normalize(<review body>) prefixed with "> ">

<response: "Fixed in <sha> — ..." or "Skipping — ...">

🤖 *Reply posted via /address-github-pr-comments*
EOF
)"
```

For an issue thread comment or a QA radar finding, use the header `> @<commenter-login> wrote:` instead of `wrote in their review (<review-state>):`; the rest of the template is the same.

The quoted, normalized body is the idempotency key for re-runs: on the next invocation, the detector's "addressed" check looks for an issue-thread comment carrying the `/address-github-pr-comments` marker whose extracted quote block equals `normalize(<review body>)`. Always include the quote — it's the matching key.

#### AI Marker

All auto-posted replies **must** include a footer marker to distinguish them from human-written replies:

```
🤖 *Reply posted via /address-github-pr-comments*
```

#### Immediate Replies ("Skipping")

When the user opts to skip an item, post the reply immediately. The body format is the same for inline and PR-level; only the endpoint differs (per the sections above):

```
Skipping — <brief rationale why this is not being addressed>

🤖 *Reply posted via /address-github-pr-comments*
```

For a PR-level review, wrap with the quote prefix shown in "PR-level Review Replies".

#### Deferred Replies ("Fixed")

When the user opts to fix an item, **defer the reply** until the fix is pushed to the remote. This applies to both inline and PR-level items:

1. Track items that need deferred replies. For inline: comment ID + description. For PR-level: reviewer login + review id + raw review body (the quote is regenerated at post time via `normalize(body)` from the "Quote-body normalization" rule above) + description of fix.
2. After all fixes are applied, prompt the user to commit and push
3. Once `git push` completes, capture the commit SHA from the push output
4. **Sync PR description**: invoke the `pr-description-sync` skill (`.agents/skills/pr-description-sync/SKILL.md`) with `branch = git rev-parse --abbrev-ref HEAD` and `pr_number = {pr_number}` from Step 2. This is the highest-drift moment in the PR lifecycle: review feedback often reshapes the API, method names, or events after the description was first written. The sub-skill is a no-op when the description is already in sync or when the user has opted out of refreshes for this repo.
5. Post deferred replies referencing the commit:

   For inline (threaded):

   ```
   Fixed in <commit_sha> — <brief description of what was changed>

   🤖 *Reply posted via /address-github-pr-comments*
   ```

   For PR-level (quote-reply on issue thread, using the "Quote-body normalization" rule and reply template above):

   ```
   > @<reviewer-login> wrote in their review (<review-state>):
   >
   <each line of normalize(<review body>) prefixed with "> ">

   Fixed in <commit_sha> — <brief description of what was changed>

   🤖 *Reply posted via /address-github-pr-comments*
   ```

If the user declines to push immediately, remind them which items still need deferred replies and provide the reply commands they can run manually later.

On a merged or closed PR, there is no push to this branch: reply with the follow-up link (a new PR or a ticket) as the "Fixed" reply once it exists.

---

### 7. Resolve Addressed Review Threads (Optional)

After all replies are posted, offer to resolve the GitHub review threads that were addressed in this run.

> **Scope**: This step applies only to **inline review comments** (Category 1). PR-level review bodies (Category 3) have no review thread to resolve — their acknowledgement is the quote-reply posted in Step 6, and they are not included here.

- **Ask**: "Would you like to resolve all addressed review threads?"
- **If no**: Skip and finish
- **If yes**: Proceed with thread resolution

#### Fetch Review Threads

Use the GitHub GraphQL API to fetch review threads for the PR:

```bash
gh api graphql -f query='
  query {
    repository(owner: "comet-ml", name: "opik") {
      pullRequest(number: PR_NUMBER) {
        reviewThreads(first: 100) {
          nodes {
            id
            isResolved
            comments(first: 1) {
              nodes {
                databaseId
              }
            }
          }
        }
      }
    }
  }
'
```

#### Match Threads to Addressed Comments

- Filter to unresolved threads only (`isResolved: false`)
- Match each thread to comments addressed in this run by comparing `databaseId` from the thread's first comment against the comment IDs that received "Fixed" or "Skipping" replies
- Only resolve threads that were actually addressed — never resolve unrelated threads

#### Resolve Threads

For each matched thread, resolve via GraphQL mutation:

```bash
gh api graphql -f query='
  mutation {
    resolveReviewThread(input: {threadId: "THREAD_NODE_ID"}) {
      thread { isResolved }
    }
  }
'
```

#### Report Results

- Report success/failure count (e.g., "Resolved 7/8 threads")
- If a resolution fails, log the error and continue with remaining threads (non-blocking)
- Gracefully handle permission errors without failing the whole command

---

### 8. Restart Follow-up Checks

At the end of every run, whether or not anything was pushed, invoke the `pr-comments-watch` skill (`.agents/skills/pr-comments-watch/SKILL.md`) with `pr_number = {pr_number}`. Reviewers answer our replies and review new pushes; the watch checks again 10 minutes after each push and prompts only when something new is pending. It is a no-op when a watch for this PR is already running (that watch restarts its schedule on each push by itself) or when the user turned follow-up checks off for this PR.

---

## Error Handling

### **GitHub CLI Errors**

- **`gh` missing or not logged in**: Stop after the check and give the setup instructions
- **API failures**: Show the `gh` error and stop

### **Branch Validation Errors**

- Invalid format: Show expected pattern and current branch
- On main: Explain this command is for feature branches only

### **PR Discovery Errors**

- No PR found for branch (in any state): Print and stop the flow
- Detector fails (`ERROR …` on stderr, non-zero exit): show the error and stop. Don't fall back to judging pending items by hand: the result would disagree with the follow-up checks.

---

## Success Criteria

The command is successful when:

1. ✅ The GitHub CLI is authenticated
2. ✅ Feature branch is validated with Opik ticket number
3. ✅ The PR for the branch is found in any state (or we clearly stop if not)
4. ✅ Pending/unaddressed feedback is listed across **all three categories** — inline review comments, issue thread comments, and PR-level review bodies — or we clearly state none
5. ✅ Proposed solutions are provided per item
6. ✅ User can choose actions (fix, skip, reply) per item
7. ✅ "Skipping" replies posted immediately with AI marker (threaded for inline; quote-reply on issue thread for PR-level review bodies)
8. ✅ "Fixed" replies posted after push with commit SHA and AI marker (same per-category posting)
9. ✅ Addressed inline review threads resolved (if user opted in); PR-level review bodies are not part of thread resolution
10. ✅ Follow-up checks restarted through `pr-comments-watch` (or skipped, with the reason)

---

## Notes

- **Repository**: Always targets `comet-ml/opik`
- **One detector**: `scripts/pending_pr_comments.py` fetches all three sources (`pulls/{N}/comments`, `issues/{N}/comments`, `pulls/{N}/reviews`) plus GraphQL `reviewThreads`, and decides what is pending, for this skill and for the follow-up checks alike. Change the rules there, with a test, not in this file.
- **Replies via gh CLI**: Uses `gh api` for posting. Inline comments → threaded reply via `in_reply_to` on `pulls/{N}/comments`. PR-level review bodies, issue thread comments and QA radar findings → quote-reply on `issues/{N}/comments` (no thread exists to attach to).
- **Quote-reply quoting**: For quote-replies, the original body must be quoted in the reply — it's how re-runs detect that the review has already been addressed (idempotency).
- **AI marker required**: Every auto-posted reply must include the `🤖 *Reply posted via /address-github-pr-comments*` footer — never omit it
- **Deferred replies**: "Fixed" replies are only posted after the fix commit is pushed to remote. Never post a "Fixed" reply before the code is on the remote.
- **User control**: Ask before proceeding with any fixes, skipping, or posting replies
- **Stateless**: Re-runs discovery and analysis on every invocation. The only state is the follow-up watch's record of which items it already prompted about, under `.git/opik-pr-comments/`; this skill always lists every pending item regardless.
- **No Delete Operations**: This command only creates and updates content; it never deletes files, comments, or other content

---

**End Command**
