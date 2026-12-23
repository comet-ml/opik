#!/usr/bin/env bash
set -euo pipefail

branch_prefix="${1:?Usage: close-superseded-bot-prs.sh <branch-prefix>}"
repo="${GITHUB_REPOSITORY:?GITHUB_REPOSITORY must be set, for example comet-ml/opik}"
summary_file="${GITHUB_STEP_SUMMARY:-/dev/null}"
pr_link() { echo "[#$1](${GITHUB_SERVER_URL:-https://github.com}/$repo/pull/$1)"; }
# The daily workflows commit with this git user.email, so any other author or committer means a person changed the PR.
bot_email="343190037+comet-ci-bot[bot]@users.noreply.github.com"
kept_open=""

keep_open() {
  echo "::warning::Left #$1 open: $2"
  echo "### Left $(pr_link "$1") open: $2" >>"$summary_file"
  kept_open+="- #$1: $2"$'\n'
}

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
  pr_json=$(gh api "repos/$repo/pulls/$pr")
  head_sha=$(jq -r .head.sha <<<"$pr_json")

  if [ -n "${CLOSE_ONLY_IF_BODY_HAS:-}" ] && ! grep -qF -- "$CLOSE_ONLY_IF_BODY_HAS" <<<"$(jq -r '.body // ""' <<<"$pr_json")"; then
    keep_open "$pr" "its description doesn't say \"$CLOSE_ONLY_IF_BODY_HAS\", so it may have changes #$NEW_PR lacks."
    continue
  fi

  human_commits=$(gh api --paginate "repos/$repo/pulls/$pr/commits" |
    jq -rs --arg bot "$bot_email" --arg github "noreply@github.com" --arg main_merge "Merge branch 'main' into " '
      add[]
      # An amended or rebased bot commit keeps the bot as author, so a person shows up only as the committer.
      | select(.commit.author.email != $bot
          or (.commit.committer.email != $bot and .commit.committer.email != $github)
          or (.commit.message | test("\nco-authored-by:"; "i")))
      # Only the "Update branch" button counts as safe: GitHub commits that merge itself. A merge a person
      # made locally can carry a hand-resolved conflict, so it counts as their work.
      | select(((.parents | length) == 2 and .commit.committer.email == $github
          and (.commit.message | startswith($main_merge))) | not)
      | "- \(.sha[0:10]) \(.commit.message | split("\n")[0])"')

  if [ -n "$human_commits" ]; then
    keep_open "$pr" "someone pushed commits to it, so closing it could lose a fix. Move them to #$NEW_PR, or close #$pr by hand."
    echo "$human_commits" >>"$summary_file"
    continue
  fi

  if [ "${DRY_RUN:-0}" = "1" ]; then
    echo "DRY_RUN: would close #$pr and delete its branch (superseded by #$NEW_PR)."
    continue
  fi

  if [ "$(gh api "repos/$repo/pulls/$pr" --jq .head.sha)" != "$head_sha" ]; then
    keep_open "$pr" "it got new commits while this step was checking it."
    continue
  fi
  gh pr close "$pr" --repo "$repo" --delete-branch --comment "Superseded by #$NEW_PR, which has the latest data."
done

if [ -n "$kept_open" ]; then
  comment="These older PRs were left open, so this one doesn't replace them yet:"$'\n\n'"$kept_open"
  if [ "${DRY_RUN:-0}" = "1" ]; then
    echo "DRY_RUN: would comment on #$NEW_PR:"$'\n'"$comment"
  else
    gh pr comment "$NEW_PR" --repo "$repo" --body "$comment"
  fi
fi
