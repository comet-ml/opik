#!/usr/bin/env bash
# Runs close-superseded-bot-prs.sh against a fake gh, so no test can touch a real PR.
set -uo pipefail
unset DRY_RUN PR_OPERATION NEW_PR CLOSE_ONLY_IF_BODY_HAS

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
# Each head read takes the next line, and the last line repeats, so a fixture can move the head mid-run.
next_head() {
  head -n 1 "$FIXTURES/head-$1"
  if [ "$(wc -l <"$FIXTURES/head-$1")" -gt 1 ]; then sed -i.bak 1d "$FIXTURES/head-$1"; fi
}
case "$*" in
  "pr list "*) cat "$FIXTURES/list.json" ;;
  "pr close "*) ;;
  "pr comment "*) ;;
  "api --paginate repos/comet-ml/opik/pulls/"*/commits)
    n=${3#repos/comet-ml/opik/pulls/}
    cat "$FIXTURES/commits-${n%/commits}.json" ;;
  "api repos/comet-ml/opik/pulls/"*" --jq .head.sha") next_head "${2#repos/comet-ml/opik/pulls/}" ;;
  "api repos/comet-ml/opik/pulls/"*)
    n=${2#repos/comet-ml/opik/pulls/}
    jq -n --arg sha "$(next_head "$n")" --rawfile body "$FIXTURES/body-$n" '{head: {sha: $sha}, body: $body}' ;;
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
bot_commit=$(commit 1111111111aa 343190037+comet-ci-bot[bot]@users.noreply.github.com 343190037+comet-ci-bot[bot]@users.noreply.github.com single "[NA] [BE][FE] chore: sync provider model definitions")
main_merge=$(commit 2222222222bb dev@comet.com noreply@github.com merge "Merge branch 'main' into ${prefix}2026-12-01-00-30-00")
human_fix=$(commit 3333333333cc dev@comet.com dev@comet.com single "[NA] [BE] fix: add the missing model params")
local_merge=$(commit 4444444444dd dev@comet.com dev@comet.com merge "Merge branch 'main' into ${prefix}2026-12-01-00-30-00")
pulled_merge=$(commit 5555555555ee dev@comet.com dev@comet.com merge "Merge branch 'main' of https://github.com/comet-ml/opik into ${prefix}2026-12-01-00-30-00")
amended_bot_commit=$(commit 6666666666ff 343190037+comet-ci-bot[bot]@users.noreply.github.com dev@comet.com single "[NA] [BE][FE] chore: sync provider model definitions")
github_rebased_bot_commit=$(commit 7777777777aa 343190037+comet-ci-bot[bot]@users.noreply.github.com noreply@github.com single "[NA] [BE][FE] chore: sync provider model definitions")
co_authored_bot_commit=$(commit 8888888888bb 343190037+comet-ci-bot[bot]@users.noreply.github.com 343190037+comet-ci-bot[bot]@users.noreply.github.com single "[NA] [BE][FE] chore: sync provider model definitions\\n\\nCo-authored-by: Dev <dev@comet.com>")

open_prs() { local IFS=,; echo "[$*]" >"$FIXTURES/list.json"; }
commits_of() {
  local n=$1; shift; local IFS=,
  echo "[$*]" >"$FIXTURES/commits-$n.json"
  echo "head-of-$n" >"$FIXTURES/head-$n"
  echo "Automated changes." >"$FIXTURES/body-$n"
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
expect_not "comments on nothing when nothing was left open" "pr comment" "$calls"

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
expect "tells the new PR that #12 was left open" "pr comment 20 --repo comet-ml/opik --body These older PRs were left open" "$calls"
expect "names #12 in that comment" "- #12: someone pushed commits to it" "$calls"
expect_not "does not name #13 in that comment" "- #13:" "$calls"

echo "keeps an older PR whose bot commit a person amended, rebased or co-authored"
open_prs "$(pr 23 "${prefix}2026-12-01-00-30-00")" "$(pr 24 "${prefix}2026-12-01-00-30-01")" \
  "$(pr 25 "${prefix}2026-12-01-00-30-02")" "$(pr 30 "${prefix}2026-12-03-00-30-00")"
commits_of 23 "$amended_bot_commit"
commits_of 24 "$co_authored_bot_commit"
commits_of 25 "$github_rebased_bot_commit"
run_closer env PR_OPERATION=created NEW_PR=30
expect_status "exit code" 0
expect_not "keeps #23 (bot author, a person as committer)" "pr close 23" "$calls"
expect_not "keeps #24 (Co-authored-by a person)" "pr close 24" "$calls"
expect "closes #25 (rebased by the Update branch button)" "pr close 25" "$calls"
expect "lists the amended commit" "- 6666666666 [NA] [BE][FE] chore: sync provider model definitions" "$summary"
expect "lists the co-authored commit" "- 8888888888 [NA] [BE][FE] chore: sync provider model definitions" "$summary"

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
expect "names #22 in the new PR's comment" "- #22: it got new commits while this step was checking it." "$calls"

echo "with CLOSE_ONLY_IF_BODY_HAS, closes only older PRs whose description has that text"
partial_note="Some provider API calls failed in this run"
open_prs "$(pr 10 "${prefix}2026-12-01-00-30-00")" "$(pr 11 "${prefix}2026-12-02-00-30-00")" "$(pr 20 "${prefix}2026-12-03-00-30-00")"
commits_of 10 "$bot_commit"
commits_of 11 "$bot_commit"
printf '**%s, so those providers kept their current models.**\n\nAutomated changes.\n' "$partial_note" >"$FIXTURES/body-10"
run_closer env PR_OPERATION=created NEW_PR=20 CLOSE_ONLY_IF_BODY_HAS="$partial_note"
expect_status "exit code" 0
expect "closes #10 (partial too)" "pr close 10" "$calls"
expect_not "keeps #11 (from a full run)" "pr close 11" "$calls"
expect "says why in the summary" "### Left [#11](https://github.com/comet-ml/opik/pull/11) open: its description doesn't say \"$partial_note\"" "$summary"
run_closer env PR_OPERATION=created NEW_PR=20
expect "without it, closes #11 as well" "pr close 11" "$calls"

echo "with the failed calls listed, closes only an older PR where exactly the same calls failed"
open_prs "$(pr 10 "${prefix}2026-12-01-00-30-00")" "$(pr 11 "${prefix}2026-12-02-00-30-00")" \
  "$(pr 12 "${prefix}2026-12-02-00-30-01")" "$(pr 20 "${prefix}2026-12-03-00-30-00")"
commits_of 10 "$bot_commit"
commits_of 11 "$bot_commit"
commits_of 12 "$bot_commit"
printf '**%s (gemini), so those providers kept their current models.**\n' "$partial_note" >"$FIXTURES/body-10"
printf '**%s (openai), so those providers kept their current models.**\n' "$partial_note" >"$FIXTURES/body-11"
printf '**%s (gemini, openai), so those providers kept their current models.**\n' "$partial_note" >"$FIXTURES/body-12"
run_closer env PR_OPERATION=created NEW_PR=20 CLOSE_ONLY_IF_BODY_HAS="$partial_note (gemini)"
expect_status "exit code" 0
expect "closes #10 (only gemini failed there too)" "pr close 10" "$calls"
expect_not "keeps #11 (gemini worked there, so it may have newer gemini models)" "pr close 11" "$calls"
expect_not "keeps #12 (the whole list has to match)" "pr close 12" "$calls"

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
expect_not "posts no comment" "pr comment" "$calls"
expect "prints the comment it would post" "DRY_RUN: would comment on #20:" "$output"

echo "fails when a close fails"
open_prs "$(pr 10 "${prefix}2026-12-01-00-30-00")" "$(pr 20 "${prefix}2026-12-03-00-30-00")"
commits_of 10 "$bot_commit"
sed -i.bak 's/"pr close "\*) ;;/"pr close "*) exit 1 ;;/' "$work_dir/bin/gh"
run_closer env PR_OPERATION=created NEW_PR=20
expect_status "exit code" 1

echo "$passed passed, $failed failed"
[ "$failed" -eq 0 ]
