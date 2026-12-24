#!/usr/bin/env bash
# Install every TypeScript integration in an empty project, next to the opik
# built from this checkout, with each `npm install` command from its README.
set -euo pipefail

sdk="$(git rev-parse --show-toplevel)/sdks/typescript"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# Builds the package in $1 and prints the path of its tarball.
pack() {
  local tarball
  cd "$1" &&
    npm ci --no-audit --no-fund >&2 &&
    npm run build >&2 &&
    tarball="$(npm pack --silent --pack-destination "$work")" &&
    echo "$work/$tarball"
}

# Fails if the published types of $1 import a package it does not declare:
# users without that package would get broken types.
check_types() {
  node - "$1" <<'EOF'
const { readFileSync } = require("node:fs");
const name = process.argv[2];
const dir = `node_modules/${name}`;
const pkg = JSON.parse(readFileSync(`${dir}/package.json`, "utf8"));
const declared = [name, ...Object.keys({ ...pkg.dependencies, ...pkg.peerDependencies })];
const types = readFileSync(`${dir}/${pkg.types}`, "utf8");
const imports = [...types.matchAll(/(?:from|import)\s*\(?\s*["']([^"'.][^"']*)["']/g)];
const undeclared = imports
  .map(([, path]) => path)
  .filter((path) => !declared.some((dep) => path === dep || path.startsWith(`${dep}/`)));
if (undeclared.length > 0) {
  console.error(`${name} types import undeclared packages: ${[...new Set(undeclared)].join(", ")}`);
  process.exit(1);
}
EOF
}

# $1: package name, $2: its tarball, $3: README command
check() {
  local args
  read -ra args <<<"${3#npm install }"
  args=("${args[@]/#$1/$2}")

  rm -rf "$work/project" &&
    mkdir "$work/project" &&
    cd "$work/project" &&
    npm init -y >/dev/null &&
    npm install --ignore-scripts --no-audit --no-fund "$opik" &&
    npm install --ignore-scripts --no-audit --no-fund "${args[@]}" &&
    node --input-type=module -e "await import('$1')" &&
    node -e "require('$1')" &&
    check_types "$1"
}

# opik-vercel creates a client on import, which needs these to be set.
export OPIK_API_KEY=unused OPIK_WORKSPACE=unused

opik="$(pack "$sdk")"
failed=()
for dir in "$sdk"/src/opik/integrations/*/; do
  name="$(basename "$dir")"
  tarball="$(pack "$dir")"
  commands="$(grep -E "^npm install $name( |$)" "$dir/README.md")" || {
    echo "::error::no 'npm install $name' command in $dir/README.md"
    exit 1
  }
  while read -r command; do
    echo "::group::$command"
    check "$name" "$tarball" "$command" </dev/null || failed+=("$command")
    echo "::endgroup::"
  done <<<"$commands"
done

echo "node $(node -v), npm $(npm -v), $(basename "$opik")"
if [ ${#failed[@]} -gt 0 ]; then
  printf '::error::failed next to the current opik, see its log group: %s\n' "${failed[@]}"
  exit 1
fi
echo "All integrations install."
