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
  human_commits=$(gh pr view "$pr" --repo "$repo" --json commits |
    jq -r --arg bot "$bot_email" --arg main_merge "Merge branch 'main'" '
      .commits[]
      | select(any(.authors[]; .email != $bot) and (.messageHeadline | startswith($main_merge) | not))
      | "- \(.oid[0:10]) \(.messageHeadline)"')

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

  gh pr close "$pr" --repo "$repo" --delete-branch --comment "Superseded by #$NEW_PR, which has the latest data."
done
