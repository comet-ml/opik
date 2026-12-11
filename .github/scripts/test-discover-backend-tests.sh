#!/usr/bin/env bash
# Runs discover-backend-tests.sh on a made-up test tree, with and without class run times.
set -uo pipefail

script="$(cd "$(dirname "$0")" && pwd)/discover-backend-tests.sh"
passed=0
failed=0

work_dir=$(mktemp -d)
trap 'rm -rf "$work_dir"' EXIT
cd "$work_dir" || exit 1
mkdir -p src/test/java/x times/run1/group times/run2/group times/run3/group

# An integration test class of this many lines
class() { { echo "MySQLContainer"; yes line | head -n $(( $2 - 1 )); } > "src/test/java/x/$1.java"; }
class SlowShortTest 10
class FastLongTest 100
class MiddleTest 20
class NewTest 50
# More classes than the 16 groups, all of the same length, so that some groups get a second class
for i in 01 02 03 04 05 06 07 08 09 10 11 12 13 14; do class "Filler${i}Test" 5; done
echo "class PlainTest {}" > src/test/java/x/PlainTest.java

split() {
  GITHUB_OUTPUT=output GITHUB_STEP_SUMMARY=summary TIMES_DIR=$1 "$script" > log 2>&1 || echo "the script failed" >> log
  matrix=$(sed -n 's/^matrix=//p' output)
  rm -f output
}

expect() {
  if [[ $2 == "$3" ]]; then
    passed=$((passed + 1))
  else
    failed=$((failed + 1))
    echo "FAIL: $1: expected '$2', got '$3'"
    cat log
  fi
}

group() { jq -r ".include[$1].tests" <<< "$matrix"; }
size() { sed -n "s/^  Group $1: [0-9]* classes (~\(.*\))$/\1/p" log; }

echo "without run times, the longest file goes first"
split ""
expect "group 1" "x.FastLongTest" "$(group 1)"
expect "group 1 size" "100 lines" "$(size 1)"
expect "group 4" "x.SlowShortTest" "$(group 4)"
# Classes of the same length go in descending name order, and the smallest group gets the next class
expect "group 5" "x.Filler14Test,x.Filler02Test" "$(group 5)"
expect "group 5 size" "10 lines" "$(size 5)"
expect "group 6" "x.Filler13Test,x.Filler01Test" "$(group 6)"
expect "group 16" "x.Filler03Test" "$(group 16)"

echo "only the unit job runs its classes in several test JVMs"
expect "unit job" "Unit Tests" "$(jq -r ".include[0].name" <<< "$matrix")"
expect "unit job classes" "x.PlainTest" "$(group 0)"
expect "unit job forks" "2" "$(jq -c ".include[0].forkCount" <<< "$matrix")"
expect "forks of the 16 groups" "[1]" "$(jq -c "[.include[1:][].forkCount] | unique" <<< "$matrix")"

echo "with run times, the slowest class goes first"
# Medians: SlowShortTest 200, MiddleTest 40, FastLongTest 10. Lines that are not "class<TAB>seconds" are skipped.
printf 'x.SlowShortTest\t200\nx.FastLongTest\t10.4\nx.MiddleTest\t40\nx.NewTest\t\n' > times/run1/group/class-times.tsv
printf 'x.SlowShortTest\t900\nx.FastLongTest\t9\nx.MiddleTest\t30\nx.NewTest\t1e999\nx.GoneTest\t50\n' > times/run2/group/class-times.tsv
printf 'x.SlowShortTest\t100\nx.FastLongTest\t10\nx.MiddleTest\t50\nnot a time\n' > times/run3/group/class-times.tsv
split times
expect "group 1" "x.SlowShortTest" "$(group 1)"
expect "group 1 size" "200 seconds" "$(size 1)"
# No time for NewTest: its 50 lines at 2 seconds per line, the median of 20, 2 and 0.1
expect "group 2" "x.NewTest" "$(group 2)"
expect "group 2 size" "100 seconds" "$(size 2)"
expect "group 3" "x.MiddleTest" "$(group 3)"
# The fillers, at 10 seconds each, tie with FastLongTest
expect "group 4" "x.Filler14Test,x.Filler01Test" "$(group 4)"
expect "group 5" "x.Filler13Test,x.FastLongTest" "$(group 5)"
expect "group 5 size" "20 seconds" "$(size 5)"

echo "$passed passed, $failed failed"
[ "$failed" -eq 0 ]
