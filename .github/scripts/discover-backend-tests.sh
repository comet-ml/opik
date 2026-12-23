#!/usr/bin/env bash
set -euo pipefail

NUM_GROUPS=16
UNIT_TIMEOUT=10
INTEGRATION_TIMEOUT=25
# Per-test timeout handed to JUnit, overriding the default in junit-platform.properties.
# CI reruns failures 3 times, so a deterministic hang costs 4x these values: 8m against the 10m
# unit wall, 16m against the 25m integration wall. Both must stay under their job timeout above,
# or the job is cancelled before Surefire can name the offending test.
UNIT_TEST_TIMEOUT=2m
INTEGRATION_TEST_TIMEOUT=4m
# Test JVMs (Surefire forks) of a job. The unit job gets 2, not one for each of the 4 CPUs of the runner:
# its tests are CPU-bound and every JVM repeats the warm-up, so a third and a fourth JVM add memory and no
# speed. A class still runs alone in its JVM, one class after another, so two unit classes can only clash
# on what leaves the JVM: a fixed port or a fixed file name. The integration groups keep one JVM, because
# their classes share the containers and the data in them.
UNIT_FORK_COUNT=2
INTEGRATION_FORK_COUNT=1
TEST_DIR="src/test/java"
# Where the "class<TAB>seconds" files of earlier runs are, if any (the workflow downloads them here)
TIMES_DIR=${TIMES_DIR:-}
PATTERN="DropwizardAppExtensionProvider\|MySQLContainer\|ClickHouseContainer\|RedisContainer\|MinIOContainer"

# Classify: integration tests reference container/Dropwizard patterns
integration_files=()
unit_files=()
while IFS= read -r file; do
  if grep -ql "$PATTERN" "$file" 2>/dev/null; then
    integration_files+=("$file")
  else
    unit_files+=("$file")
  fi
done < <(find "$TEST_DIR" -name "*Test.java" -o -name "*Tests.java" | sort)

echo "Classified ${#unit_files[@]} unit test classes and ${#integration_files[@]} integration test classes"

# Convert file path to Maven class pattern: com.foo.BarTest
to_class() { echo "$1" | sed "s|^$TEST_DIR/||;s|/|.|g;s|\.java$||"; }

# Build unit test list
unit_list=""
for f in "${unit_files[@]}"; do
  c=$(to_class "$f")
  unit_list="${unit_list:+$unit_list,}$c"
done

# Balanced split: weigh each integration class, sort by weight desc,
# then greedy-assign each to the smallest group.
# The weight is the mean of the class's run times in TIMES_DIR, in seconds: a class is faster or slower with the
# runner its job gets, and a mean of many runs evens that out. A class with no time there (a new class, or no
# earlier run to read) is weighed by its line count, at the median seconds per line of the classes that have one.
declare -a group_size group_list
for ((i=1; i<=NUM_GROUPS; i++)); do
  group_size[i]=0
  group_list[i]=""
done

# Each file with its class name, the name its run times are recorded under
classes=()
for f in "${integration_files[@]}"; do
  classes+=("$f" "$(to_class "$f")")
done

# Captured first, so that a failure here stops the script instead of leaving the groups empty
weights=$(python3 - "$TIMES_DIR" "${classes[@]}" <<'PY'
import glob
import re
import statistics
import sys

times_dir, *pairs = sys.argv[1:]
files = pairs[::2]
samples = {}
for path in glob.glob(f"{times_dir}/**/*.tsv", recursive=True) if times_dir else []:
    with open(path, errors="replace") as lines:
        for line in lines:
            # Anything else, such as a report without a time, leaves the class to its line count
            if match := re.fullmatch(r"(\S+)\t(\d{1,6}(?:\.\d+)?)\n?", line):
                samples.setdefault(match[1], []).append(float(match[2]))

classes = {}
for path, name in zip(files, pairs[1::2]):
    with open(path, "rb") as source:
        classes[path] = (source.read().count(b"\n"), statistics.mean(samples[name]) if name in samples else None)
rates = [seconds / max(lines, 1) for lines, seconds in classes.values() if seconds is not None]
rate = statistics.median(rates) if rates else 1
print(f"Run times found for {len(rates)} of {len(files)} integration classes", file=sys.stderr)
print("seconds" if rates else "lines")
# At least 1, so that every group gets a class before any group gets a second one
weights = {
    path: max(1, round(lines * rate if seconds is None else seconds)) for path, (lines, seconds) in classes.items()
}
for path in sorted(files, key=lambda path: (weights[path], path), reverse=True):
    print(weights[path], path)
PY
)

{
  read -r unit
  while IFS=' ' read -r weight file; do
    min_g=1
    for ((i=2; i<=NUM_GROUPS; i++)); do
      if (( group_size[i] < group_size[min_g] )); then
        min_g=$i
      fi
    done
    group_size[min_g]=$(( group_size[min_g] + weight ))
    c=$(to_class "$file")
    group_list[min_g]="${group_list[$min_g]:+${group_list[$min_g]},}$c"
  done
} <<< "$weights"

echo "Balanced ${#integration_files[@]} integration classes into $NUM_GROUPS groups"
for ((i=1; i<=NUM_GROUPS; i++)); do
  count=$(echo "${group_list[$i]}" | tr ',' '\n' | grep -c '.' || true)
  echo "  Group $i: $count classes (~${group_size[$i]} $unit)"
done

# Build JSON matrix: unit tests + N integration groups
matrix="{\"include\":["
matrix+="{\"name\":\"Unit Tests\",\"tests\":\"$unit_list\",\"timeout\":$UNIT_TIMEOUT,\"testTimeout\":\"$UNIT_TEST_TIMEOUT\",\"forkCount\":$UNIT_FORK_COUNT}"
for ((i=1; i<=NUM_GROUPS; i++)); do
  matrix+=",{\"name\":\"Integration Group $i\",\"tests\":\"${group_list[$i]}\",\"timeout\":$INTEGRATION_TIMEOUT,\"testTimeout\":\"$INTEGRATION_TEST_TIMEOUT\",\"forkCount\":$INTEGRATION_FORK_COUNT}"
done
matrix+="]}"
echo "matrix=$matrix" >> "$GITHUB_OUTPUT"
echo "Matrix written to GITHUB_OUTPUT ($(( NUM_GROUPS + 1 )) jobs: 1 unit + $NUM_GROUPS integration)"

# Summary
{
  echo "### Test Split Summary"
  echo "- **Unit tests**: ${#unit_files[@]} classes"
  echo "- **Integration tests**: ${#integration_files[@]} classes in $NUM_GROUPS groups"
  for ((i=1; i<=NUM_GROUPS; i++)); do
    count=$(echo "${group_list[$i]}" | tr ',' '\n' | grep -c '.' || true)
    echo "  - Group $i: $count classes (~${group_size[$i]} $unit)"
  done
} >> "$GITHUB_STEP_SUMMARY"
