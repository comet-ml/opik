#!/usr/bin/env bash
# Runs close-superseded-bot-prs.sh against a fake gh, so no test can touch a real PR.
set -uo pipefail
unset DRY_RUN PR_OPERATION NEW_PR KEEP_OPEN_REASON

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
case "$*" in
  "pr list "*) cat "$FIXTURES/list.json" ;;
  "pr close "*) ;;
  "api --paginate repos/comet-ml/opik/pulls/"*/commits)
    n=${3#repos/comet-ml/opik/pulls/}
    cat "$FIXTURES/commits-${n%/commits}.json" ;;
  "api repos/comet-ml/opik/pulls/"*" --jq .head.sha")
    # Each read takes the next line, and the last line repeats, so a fixture can move the head mid-run.
    heads="$FIXTURES/head-${2#repos/comet-ml/opik/pulls/}"
    head -n 1 "$heads"
    if [ "$(wc -l <"$heads")" -gt 1 ]; then sed -i.bak 1d "$heads"; fi ;;
  *) echo "unexpected gh call: $*" >&2; exit 1 ;;
esac
EOF
chmod +x "$work_dir/bin/gh"

pr() { echo "{\"number\":$1,\"headRefName\":\"$2\",\"isCrossRepository\":${3:-false}}"; }
commit() {
  local parents='[{}]'
  [ "$4" = merge ] && parents='[{},{}]'
  printf '{"sha":"%s","parents":%s,"commit":{"author":{"email":"%s"},"committer":{"email":"%s"},"message":"%s\\n\\nbody"}}\n' \
    "$1" "$parents" "$2" "$3" "$5"
}
bot_commit=$(commit 1111111111aa github-actions@comet.com github-actions@comet.com single "[NA] [BE][FE] chore: sync provider model definitions")
main_merge=$(commit 2222222222bb dev@comet.com noreply@github.com merge "Merge branch 'main' into ${prefix}2026-12-01-00-30-00")
human_fix=$(commit 3333333333cc dev@comet.com dev@comet.com single "[NA] [BE] fix: add the missing model params")
local_merge=$(commit 4444444444dd dev@comet.com dev@comet.com merge "Merge branch 'main' into ${prefix}2026-12-01-00-30-00")
pulled_merge=$(commit 5555555555ee dev@comet.com dev@comet.com merge "Merge branch 'main' of https://github.com/comet-ml/opik into ${prefix}2026-12-01-00-30-00")

open_prs() { local IFS=,; echo "[$*]" >"$FIXTURES/list.json"; }
commits_of() {
  local n=$1; shift; local IFS=,
  echo "[$*]" >"$FIXTURES/commits-$n.json"
  echo "head-of-$n" >"$FIXTURES/head-$n"
}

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
expect_not "does not read the new PR" "pulls/20" "$calls"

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

echo "keeps an older PR with a merge a person made, whatever its subject"
open_prs "$(pr 17 "${prefix}2026-12-01-00-30-00")" "$(pr 18 "${prefix}2026-12-02-00-30-00")" "$(pr 20 "${prefix}2026-12-03-00-30-00")"
commits_of 17 "$bot_commit" "$local_merge"
commits_of 18 "$bot_commit" "$pulled_merge"
run_closer env PR_OPERATION=created NEW_PR=20
expect_status "exit code" 0
expect_not "keeps #17 (local merge, Update-branch subject)" "pr close 17" "$calls"
expect_not "keeps #18 (git pull merge)" "pr close 18" "$calls"
expect "lists the local merge" "- 4444444444 Merge branch 'main' into" "$summary"
expect "lists the pulled merge" "- 5555555555 Merge branch 'main' of https://github.com/comet-ml/opik" "$summary"

echo "reads every page of commits"
open_prs "$(pr 19 "${prefix}2026-12-01-00-30-00")" "$(pr 20 "${prefix}2026-12-03-00-30-00")"
commits_of 19 "$bot_commit"
echo "[$human_fix]" >>"$FIXTURES/commits-19.json"
run_closer env PR_OPERATION=created NEW_PR=20
expect_status "exit code" 0
expect_not "keeps #19 (human fix on page 2)" "pr close 19" "$calls"
expect "lists the page-2 commit" "- 3333333333" "$summary"

echo "keeps an older PR whose head moves while it is being checked"
open_prs "$(pr 22 "${prefix}2026-12-01-00-30-00")" "$(pr 30 "${prefix}2026-12-03-00-30-00")"
commits_of 22 "$bot_commit"
printf 'head-before\nhead-after\n' >"$FIXTURES/head-22"
run_closer env PR_OPERATION=created NEW_PR=30
expect_status "exit code" 0
expect_not "keeps #22" "pr close 22" "$calls"
expect "warns in the log" "::warning::Left #22 open: it got new commits while this step was checking it." "$output"

echo "keeps every older PR when the run says why"
open_prs "$(pr 10 "${prefix}2026-12-01-00-30-00")" "$(pr 20 "${prefix}2026-12-03-00-30-00")"
commits_of 10 "$bot_commit"
run_closer env PR_OPERATION=created NEW_PR=20 KEEP_OPEN_REASON="some provider API calls failed in this run"
expect_status "exit code" 0
expect_not "calls no gh" "pr " "$calls"
expect "says why in the summary" "Kept the older PRs open: some provider API calls failed in this run." "$summary"

echo "ignores other branch prefixes, forks and newer PRs"
open_prs "$(pr 14 "github-actions/NA-automatically-update-model-prices-file-2026-12-01")" \
  "$(pr 15 "${prefix}2026-12-01-00-30-00" true)" \
  "$(pr 16 "sasha/${prefix}copy")" \
  "$(pr 20 "${prefix}2026-12-03-00-30-00")" \
  "$(pr 21 "${prefix}2026-12-03-00-31-00")"
run_closer env PR_OPERATION=created NEW_PR=20
expect_status "exit code" 0
expect_not "closes nothing" "pr close" "$calls"
expect_not "reads no commits" "/commits" "$calls"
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
sed -i.bak 's/"pr close "\*) ;;/"pr close "*) exit 1 ;;/' "$work_dir/bin/gh"
run_closer env PR_OPERATION=created NEW_PR=20
expect_status "exit code" 1

echo "$passed passed, $failed failed"
[ "$failed" -eq 0 ]
