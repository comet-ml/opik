#!/usr/bin/env bash
# Usage: collect.sh [PR number or URL]. With no argument, collects the current branch against main.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$(git rev-parse --show-toplevel)"
tmp="${TMPDIR:-/tmp}"
out="$(mktemp -d "${tmp%/}/oort-review.XXXXXX")"

# A person's git settings can change how a diff looks, and added-lines.awk then finds nothing.
plain_diff() {
  git diff --no-ext-diff --no-color --src-prefix=a/ --dst-prefix=b/ "$@"
}

if [ $# -gt 0 ]; then
  gh auth status >/dev/null 2>&1 || { echo "gh is not signed in. Run: gh auth login" >&2; exit 1; }
  gh pr diff "$1" --color never >"$out/oort.diff"
  gh pr view "$1" --json title,body >"$out/oort-pr.json"
  url="$(gh pr view "$1" --json url -q .url)"
  git fetch -q "${url%/pull/*}" "pull/${url##*/}/head"
  commit="$(git rev-parse FETCH_HEAD)"
else
  # In a fork, origin/main is often behind.
  base=origin/main
  if git rev-parse -q --verify upstream/main >/dev/null; then base=upstream/main; fi
  plain_diff "$(git merge-base "$base" HEAD)" >"$out/oort.diff"
  git ls-files -z --others --exclude-standard -- apps/opik-frontend/src |
    while IFS= read -r -d '' file; do
      # --no-index exits with 1 when the files differ, which they always do here.
      plain_diff --no-index /dev/null "$file" >>"$out/oort.diff" || true
    done
fi

awk -f "$here/added-lines.awk" "$out/oort.diff" >"$out/oort-added.txt"
echo "$out"
wc -l <"$out/oort-added.txt" | awk '{print $1 " added lines to check"}'
if [ -n "${commit:-}" ]; then echo "PR commit: $commit"; fi
