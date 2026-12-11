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
# Surefire forks per job. Unit tests start no containers, so they take more forks than the runner's 4 cores
# would suggest; each integration fork brings its own containers (ContainerForks), so those stay at 2.
UNIT_FORKS=4
INTEGRATION_FORKS=2
TEST_DIR="src/test/java"
PATTERN="DropwizardAppExtensionProvider\|MySQLContainer\|ClickHouseContainer\|ClonedDatabases\|RedisContainer\|MinIOContainer"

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

# Balanced split by measured class duration (backend-test-durations.tsv, regenerate with
# update-backend-test-durations.py). A class with no measured duration is estimated from its line count
# at the average seconds per line of the measured classes. Then greedy-assign the longest class first to
# the group with the least work.
DURATIONS_FILE="$(dirname "${BASH_SOURCE[0]}")/backend-test-durations.tsv"
declare -a group_size group_list
for ((i=1; i<=NUM_GROUPS; i++)); do
  group_size[i]=0
  group_list[i]=""
done

while IFS=' ' read -r millis file; do
  min_g=1
  for ((i=2; i<=NUM_GROUPS; i++)); do
    if (( group_size[i] < group_size[min_g] )); then
      min_g=$i
    fi
  done
  group_size[min_g]=$(( group_size[min_g] + millis ))
  c=$(to_class "$file")
  group_list[min_g]="${group_list[$min_g]:+${group_list[$min_g]},}$c"
done < <(
  for f in "${integration_files[@]}"; do
    echo "$(to_class "$f") $(wc -l < "$f") $f"
  done | awk -v durations="$DURATIONS_FILE" '
    BEGIN { while ((getline line < durations) > 0) { split(line, kv, "\t"); seconds[kv[1]] = kv[2] } }
    { cls[NR] = $1; lines[NR] = $2; file[NR] = $3
      if ($1 in seconds) { known_seconds += seconds[$1]; known_lines += $2 } }
    END {
      per_line = known_lines > 0 ? known_seconds / known_lines : 0.05
      for (i = 1; i <= NR; i++) {
        s = (cls[i] in seconds) ? seconds[cls[i]] : lines[i] * per_line
        printf "%d %s\n", s * 1000, file[i]
      }
    }' | sort -rn
)

echo "Balanced ${#integration_files[@]} integration classes into $NUM_GROUPS groups"
for ((i=1; i<=NUM_GROUPS; i++)); do
  count=$(echo "${group_list[$i]}" | tr ',' '\n' | grep -c '.' || true)
  echo "  Group $i: $count classes (~$(( group_size[i] / 1000 ))s)"
done

# Build JSON matrix: unit tests + N integration groups
matrix="{\"include\":["
matrix+="{\"name\":\"Unit Tests\",\"tests\":\"$unit_list\",\"timeout\":$UNIT_TIMEOUT,\"testTimeout\":\"$UNIT_TEST_TIMEOUT\",\"forks\":$UNIT_FORKS}"
for ((i=1; i<=NUM_GROUPS; i++)); do
  matrix+=",{\"name\":\"Integration Group $i\",\"tests\":\"${group_list[$i]}\",\"timeout\":$INTEGRATION_TIMEOUT,\"testTimeout\":\"$INTEGRATION_TEST_TIMEOUT\",\"forks\":$INTEGRATION_FORKS}"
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
    echo "  - Group $i: $count classes (~$(( group_size[i] / 1000 ))s)"
  done
} >> "$GITHUB_STEP_SUMMARY"
