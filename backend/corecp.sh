#!/usr/bin/env bash
# Prints the class path of the runtime compiled programs run on: core's jar and its dependencies
# (cached in backend/_build/core.cp, refreshed when core's pom changes).
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(dirname "$here")
cache=$here/_build/core.cp
mkdir -p "$here/_build"
if [ ! -s "$cache" ] || [ "$root/core/target/classes/META-INF/ocaml4j/version" -nt "$cache" ] || [ "$root/core/pom.xml" -nt "$cache" ]; then
  (cd "$root" && "$root/scripts/capped.sh" -m 4G -t 600 mvn -o -q dependency:build-classpath -pl core \
     -Dmdep.includeScope=compile -Dmdep.outputFile="$cache.deps" >/dev/null 2>&1)
  # without the test libraries (managed as test scope, still listed by the plugin)
  deps=$(tr ':' '\n' < "$cache.deps" | grep -vE '/org/junit/|/opentest4j/|/apiguardian/' | paste -sd: -)
  echo "$root/core/target/ocaml4j-core-$(<"$root/core/target/classes/META-INF/ocaml4j/version").jar${deps:+:$deps}" > "$cache"
fi
cat "$cache"
