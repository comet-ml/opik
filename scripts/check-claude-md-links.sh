#!/usr/bin/env bash
# Every AGENTS.md needs a CLAUDE.md beside it that git stores as a symlink to
# AGENTS.md (Claude Code reads CLAUDE.md), and a CLAUDE.md needs its AGENTS.md.
# Reads the staged git entries, so it gives the same answer where symlinks are off.
set -uo pipefail

rc=0
for path in "$@"; do
    dir=$(dirname "$path")
    claude="${dir#./}/CLAUDE.md"
    claude="${claude#./}"
    if [ ! -e "$dir/AGENTS.md" ]; then
        echo "$claude: guidance goes in AGENTS.md. Rename it to $dir/AGENTS.md and add the CLAUDE.md symlink."
        rc=1
        continue
    fi
    read -r mode blob _ < <(git ls-files -s -- "$claude")
    if [ "${mode:-}" != 120000 ] || [ "$(git cat-file -p "$blob")" != AGENTS.md ]; then
        echo "$claude must be a symlink to AGENTS.md: run 'ln -sf AGENTS.md CLAUDE.md' in $dir and stage it."
        echo "  This needs symlink support (git config core.symlinks true; on Windows, Developer Mode)."
        rc=1
    fi
done
exit $rc
