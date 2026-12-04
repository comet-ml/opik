#!/usr/bin/env bash
set -euo pipefail

branch_prefix="${1:?Usage: close-superseded-bot-prs.sh <branch-prefix>}"
repo="${GITHUB_REPOSITORY:?GITHUB_REPOSITORY must be set, for example comet-ml/opik}"
summary_file="${GITHUB_STEP_SUMMARY:-/dev/null}"
pr_link() { echo "[#$1](${GITHUB_SERVER_URL:-https://github.com}/$repo/pull/$1)"; }
# The daily workflows commit with this git user.email, so any other author means a person pushed to the PR.
bot_email="github-actions@comet.com"

if [ "${PR_OPERATION:-}" != "created" ] || [ -z "${NEW_PR:-}" ]; then
  echo "No new PR was opened (operation: '${PR_OPERATION:-}'), so the open PRs stay as they are."
  exit 0
fi

if [ -n "${KEEP_OPEN_REASON:-}" ]; then
  echo "Kept the older ${branch_prefix}* PRs open: $KEEP_OPEN_REASON."
  echo "Kept the older PRs open: $KEEP_OPEN_REASON." >>"$summary_file"
  exit 0
fi

# Only PRs with a lower number: if two runs overlap, neither may close the other's newer PR.
older_prs=$(gh pr list --repo "$repo" --state open --limit 1000 --json number,headRefName,isCrossRepository |
  jq -r --arg prefix "$branch_prefix" --argjson new_pr "$NEW_PR" '
    .[]
    | select((.isCrossRepository | not) and (.headRefName | startswith($prefix)) and .number < $new_pr)
    | .number')

if [ -z "$older_prs" ]; then
  echo "No older open PR on a ${branch_prefix}* branch."
  exit 0
fi

for pr in $older_prs; do
  head_sha=$(gh api "repos/$repo/pulls/$pr" --jq .head.sha)
  human_commits=$(gh api --paginate "repos/$repo/pulls/$pr/commits" |
    jq -rs --arg bot "$bot_email" --arg main_merge "Merge branch 'main' into " '
      add[]
      | select(.commit.author.email != $bot)
      # Only the "Update branch" button counts as safe: GitHub commits that merge itself. A merge a person
      # made locally can carry a hand-resolved conflict, so it counts as their work.
      | select(((.parents | length) == 2 and .commit.committer.email == "noreply@github.com"
          and (.commit.message | startswith($main_merge))) | not)
      | "- \(.sha[0:10]) \(.commit.message | split("\n")[0])"')

  if [ -n "$human_commits" ]; then
    echo "::warning::Left #$pr open: someone pushed commits to it. Move them to #$NEW_PR, or close #$pr by hand."
    {
      echo "### Left $(pr_link "$pr") open"
      echo "Someone pushed these commits to it, so closing it could lose a fix. Move them to $(pr_link "$NEW_PR"), or close #$pr by hand."
      echo
      echo "$human_commits"
    } >>"$summary_file"
    continue
  fi

  if [ "${DRY_RUN:-0}" = "1" ]; then
    echo "DRY_RUN: would close #$pr and delete its branch (superseded by #$NEW_PR)."
    continue
  fi

  if [ "$(gh api "repos/$repo/pulls/$pr" --jq .head.sha)" != "$head_sha" ]; then
    echo "::warning::Left #$pr open: it got new commits while this step was checking it."
    continue
  fi
  gh pr close "$pr" --repo "$repo" --delete-branch --comment "Superseded by #$NEW_PR, which has the latest data."
done
