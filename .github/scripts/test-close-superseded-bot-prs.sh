#!/usr/bin/env bash
# Runs close-superseded-bot-prs.sh against a fake gh, so no test can touch a real PR.
set -uo pipefail
unset DRY_RUN PR_OPERATION NEW_PR

script="$(cd "$(dirname "$0")" && pwd)/close-superseded-bot-prs.sh"
prefix="github-actions/NA-sync-provider-models-"
passed=0
failed=0

work_dir=$(mktemp -d)
trap 'rm -rf "$work_dir"' EXIT
mkdir "$work_dir/bin" "$work_dir/fixtures"
export GH_CALLS="$work_dir/gh-calls" FIXTURES="$work_dir/fixtures"

cat >"$work_dir/bin/gh" <<'EOF'
#!/usr/bin/env bash
echo "$*" >>"$GH_CALLS"
case "$1 $2" in
  "pr list") cat "$FIXTURES/list.json" ;;
  "pr view") cat "$FIXTURES/commits-$3.json" ;;
  "pr close") ;;
  *) echo "unexpected gh call: $*" >&2; exit 1 ;;
esac
EOF
chmod +x "$work_dir/bin/gh"

pr() { echo "{\"number\":$1,\"headRefName\":\"$2\",\"isCrossRepository\":${3:-false}}"; }
bot_commit='{"oid":"1111111111aa","messageHeadline":"[NA] [BE][FE] chore: sync provider model definitions","authors":[{"email":"github-actions@comet.com","login":"CometActions"}]}'
main_merge='{"oid":"2222222222bb","messageHeadline":"Merge branch '"'main'"' into github-actions/NA-sync-provider-models-2026-…","authors":[{"email":"dev@comet.com","login":"dev"}]}'
human_fix='{"oid":"3333333333cc","messageHeadline":"[NA] [BE] fix: add the missing model params","authors":[{"email":"dev@comet.com","login":"dev"}]}'

open_prs() { local IFS=,; echo "[$*]" >"$FIXTURES/list.json"; }
commits_of() { local n=$1; shift; local IFS=,; echo "{\"commits\":[$*]}" >"$FIXTURES/commits-$n.json"; }

run_closer() {
  : >"$GH_CALLS"
  : >"$work_dir/summary"
  output=$(PATH="$work_dir/bin:$PATH" GITHUB_REPOSITORY=comet-ml/opik GITHUB_STEP_SUMMARY="$work_dir/summary" \
    "$@" "$script" "$prefix" 2>&1)
  status=$?
  calls=$(cat "$GH_CALLS")
  summary=$(cat "$work_dir/summary")
}

expect_status() {
  if [ "$status" -eq "$2" ]; then
    passed=$((passed + 1))
  else
    failed=$((failed + 1))
    printf '  FAIL: %s\n    expected exit code %s, got %s\n    output: %s\n' "$1" "$2" "$status" "$output"
  fi
}

expect() {
  if grep -qF -- "$2" <<<"$3"; then
    passed=$((passed + 1))
  else
    failed=$((failed + 1))
    printf '  FAIL: %s\n    expected to find: %s\n    in: %s\n' "$1" "$2" "$3"
  fi
}

expect_not() {
  if grep -qF -- "$2" <<<"$3"; then
    failed=$((failed + 1))
    printf '  FAIL: %s\n    did not expect: %s\n    in: %s\n' "$1" "$2" "$3"
  else
    passed=$((passed + 1))
  fi
}

echo "closes older PRs that only have bot commits and merges from main"
open_prs "$(pr 10 "${prefix}2026-12-01-00-30-00")" "$(pr 11 "${prefix}2026-12-02-00-30-00")" "$(pr 20 "${prefix}2026-12-03-00-30-00")"
commits_of 10 "$bot_commit"
commits_of 11 "$bot_commit" "$main_merge"
run_closer env PR_OPERATION=created NEW_PR=20
expect_status "exit code" 0
expect "closes #10" "pr close 10 --repo comet-ml/opik --delete-branch --comment Superseded by #20, which has the latest data." "$calls"
expect "closes #11" "pr close 11 --repo comet-ml/opik --delete-branch --comment Superseded by #20, which has the latest data." "$calls"
expect_not "leaves the new PR alone" "pr close 20" "$calls"
expect_not "does not read the new PR" "pr view 20" "$calls"

echo "keeps an older PR that has a human fix and says so in the summary"
open_prs "$(pr 12 "${prefix}2026-12-01-00-30-00")" "$(pr 13 "${prefix}2026-12-02-00-30-00")" "$(pr 20 "${prefix}2026-12-03-00-30-00")"
commits_of 12 "$bot_commit" "$main_merge" "$human_fix"
commits_of 13 "$bot_commit"
run_closer env PR_OPERATION=created NEW_PR=20
expect_status "exit code" 0
expect_not "keeps #12" "pr close 12" "$calls"
expect "still closes #13" "pr close 13" "$calls"
expect "warns in the log" "::warning::Left #12 open" "$output"
expect "names #12 in the summary" "### Left [#12](https://github.com/comet-ml/opik/pull/12) open" "$summary"
expect "lists the human commit" "- 3333333333 [NA] [BE] fix: add the missing model params" "$summary"
expect_not "does not list the merge from main" "2222222222" "$summary"

echo "ignores other branch prefixes, forks and newer PRs"
open_prs "$(pr 14 "github-actions/NA-automatically-update-model-prices-file-2026-12-01")" \
  "$(pr 15 "${prefix}2026-12-01-00-30-00" true)" \
  "$(pr 16 "sasha/${prefix}copy")" \
  "$(pr 20 "${prefix}2026-12-03-00-30-00")" \
  "$(pr 21 "${prefix}2026-12-03-00-31-00")"
run_closer env PR_OPERATION=created NEW_PR=20
expect_status "exit code" 0
expect_not "closes nothing" "pr close" "$calls"
expect_not "reads no commits" "pr view" "$calls"
expect "says there is nothing to close" "No older open PR on a ${prefix}* branch." "$output"

echo "does nothing when nothing else is open"
open_prs "$(pr 20 "${prefix}2026-12-03-00-30-00")"
run_closer env PR_OPERATION=created NEW_PR=20
expect_status "exit code" 0
expect_not "closes nothing" "pr close" "$calls"

echo "does nothing when the run did not create a PR"
open_prs "$(pr 10 "${prefix}2026-12-01-00-30-00")"
commits_of 10 "$bot_commit"
for operation in none updated closed ""; do
  run_closer env PR_OPERATION="$operation" NEW_PR=20
  expect_status "exit code for '$operation'" 0
  expect_not "calls no gh for '$operation'" "pr " "$calls"
done
run_closer env PR_OPERATION=created NEW_PR=
expect_status "exit code without a PR number" 0
expect_not "calls no gh without a PR number" "pr " "$calls"

echo "DRY_RUN=1 only prints"
open_prs "$(pr 10 "${prefix}2026-12-01-00-30-00")" "$(pr 12 "${prefix}2026-12-02-00-30-00")" "$(pr 20 "${prefix}2026-12-03-00-30-00")"
commits_of 10 "$bot_commit"
commits_of 12 "$bot_commit" "$human_fix"
run_closer env DRY_RUN=1 PR_OPERATION=created NEW_PR=20
expect_status "exit code" 0
expect_not "closes nothing" "pr close" "$calls"
expect "prints what it would close" "DRY_RUN: would close #10 and delete its branch (superseded by #20)." "$output"
expect "still warns about the human fix" "::warning::Left #12 open" "$output"

echo "fails when a close fails"
open_prs "$(pr 10 "${prefix}2026-12-01-00-30-00")" "$(pr 20 "${prefix}2026-12-03-00-30-00")"
commits_of 10 "$bot_commit"
sed -i.bak 's/"pr close") ;;/"pr close") exit 1 ;;/' "$work_dir/bin/gh"
run_closer env PR_OPERATION=created NEW_PR=20
expect_status "exit code" 1

echo "$passed passed, $failed failed"
[ "$failed" -eq 0 ]
