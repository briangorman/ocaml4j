#!/usr/bin/env bash
# Renaissance workloads in OCaml (compiled by ocamljc), Java, Scala and Clojure, measured by
# Renaissance's own harness on GraalVM, HotSpot and OpenJ9. See README.md.
#
#   backend/bench/renaissance/run.sh [build | run [JVM...] | all]   (default: all)
#
# build  fetches Renaissance (pinned tag) into $RENAISSANCE_DIR, adds the ocaml4j benchmark
#        group to it, builds the OCaml library's jar (ocamlj lib) and Renaissance's bundle
# run    runs the group (and the original workloads, as a check) on each JVM: graalvm,
#        hotspot, openj9 (default: graalvm and hotspot; OpenJ9 is not a target), writing results/<jvm>/<benchmark>.json and .csv
#
# Environment: GRAALVM_HOME, HOTSPOT_HOME, OPENJ9_HOME (the JDKs), RENAISSANCE_DIR,
# REPETITIONS (default: each benchmark's own), BENCHMARKS (default: the group and the
# originals), CONFIG (Renaissance configuration, e.g. test), HEAP (default 4g),
# RESULTS_DIR (default: results beside this script),
# RENAISSANCE_ALL=1 (build every Renaissance benchmark, not only the ones compared here).
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../.." && pwd)
capped="$root/scripts/capped.sh"

RENAISSANCE_TAG=v0.16.2
RENAISSANCE_COMMIT=c39a7bdf0fbe08c3d347129a37d1870d1e30ceed
RENAISSANCE_DIR=${RENAISSANCE_DIR:-$HOME/.cache/ocaml4j/renaissance-${RENAISSANCE_TAG#v}}
GRAALVM_HOME=${GRAALVM_HOME:-$HOME/.local/opt/graalvm-community-openjdk-25.0.2+10.1}
HOTSPOT_HOME=${HOTSPOT_HOME:-$HOME/.local/opt/jdk-25.0.5.1+2}
OPENJ9_HOME=${OPENJ9_HOME:-$HOME/.local/opt/semeru/jdk-25.0.5.0}
HEAP=${HEAP:-4g}
# every workload in each language, then Renaissance's original
default_benchmarks() {
  local w l out=()
  for w in mnemonics par-mnemonics scala-kmeans fj-kmeans; do
    for l in ocaml java scala clojure; do out+=("$w-$l"); done
    out+=("$w")
  done
  local IFS=,; echo "${out[*]}"
}
BENCHMARKS=${BENCHMARKS:-$(default_benchmarks)}
results="${RESULTS_DIR:-$here/results}"

# The same flags for every language: ocaml4j's runtime needs native access (its C API bridge),
# jdk.internal.vm (effects on continuations) and Unsafe's memory access.
JVM_FLAGS=(-Xms"$HEAP" -Xmx"$HEAP" --enable-native-access=ALL-UNNAMED
  --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED --sun-misc-unsafe-memory-access=allow)

jdk_home() {
  case $1 in
    graalvm) echo "$GRAALVM_HOME" ;;
    hotspot) echo "$HOTSPOT_HOME" ;;
    openj9) echo "$OPENJ9_HOME" ;;
    *) echo "unknown JVM $1 (graalvm, hotspot or openj9)" >&2; exit 2 ;;
  esac
}

fetch() {
  if [ ! -d "$RENAISSANCE_DIR/.git" ]; then
    mkdir -p "$(dirname "$RENAISSANCE_DIR")"
    git clone --quiet --depth 1 --branch "$RENAISSANCE_TAG" \
      https://github.com/renaissance-benchmarks/renaissance.git "$RENAISSANCE_DIR"
  fi
  local head
  head=$(git -C "$RENAISSANCE_DIR" rev-parse HEAD)
  if [ "$head" != "$RENAISSANCE_COMMIT" ]; then
    echo "$RENAISSANCE_DIR is at $head, expected $RENAISSANCE_TAG ($RENAISSANCE_COMMIT)" >&2
    exit 1
  fi
}

# Adds the subproject to build.sbt and to the list of benchmark projects; unless
# RENAISSANCE_ALL=1, that list keeps only dummy (the harness's tests), the projects of the
# original workloads (jdk-streams, jdk-concurrent, scala-stdlib) and ocaml4j, so that the
# build does not fetch Spark, Neo4j and the rest.
patch_build() {
  local sbt="$RENAISSANCE_DIR/build.sbt"
  git -C "$RENAISSANCE_DIR" checkout --quiet -- build.sbt
  python3 - "$sbt" "$here/ocaml4j.sbt.in" "${RENAISSANCE_ALL:-0}" <<'EOF'
import re, sys
path, fragment, everything = sys.argv[1], open(sys.argv[2]).read(), sys.argv[3] == "1"
s = open(path).read()
anchor = "val renaissanceBenchmarks: Seq[Project] = Seq("
assert s.count(anchor) == 1, "build.sbt: renaissanceBenchmarks not found"
start = s.index(anchor)
end = s.index(")", start)
if everything:
    body = s[start + len(anchor):end].rstrip() + ",\n  ocaml4jBenchmarks\n"
else:
    body = ("\n  dummyBenchmarks,\n  jdkConcurrentBenchmarks,\n  jdkStreamsBenchmarks,\n"
            "  scalaStdlibBenchmarks,\n  ocaml4jBenchmarks\n")
s = s[:start] + fragment + "\n" + anchor + body + s[end:]
open(path, "w").write(s)
EOF
}

build() {
  fetch
  # the OCaml library: ocamljc's classes and the Java facade
  (cd "$here/ocaml" && PATH="$root/bin:$PATH" "$capped" -m 8G -t 1800 ocamlj lib)
  local dst="$RENAISSANCE_DIR/benchmarks/ocaml4j"
  rm -rf "$dst"
  cp -r "$here/benchmarks/ocaml4j" "$dst"
  mkdir -p "$dst/lib"
  cp "$here"/ocaml/target/renaissance-ocaml-*.jar "$dst/lib/"
  cp "$root/core/target/ocaml4j-core-$(<"$root/core/target/classes/META-INF/ocaml4j/version").jar" "$dst/lib/"
  patch_build
  (cd "$RENAISSANCE_DIR" && JAVA_HOME="$GRAALVM_HOME" PATH="$GRAALVM_HOME/bin:$PATH" \
    "$capped" -m 12G -t 3600 tools/sbt/bin/sbt -batch renaissancePackage)
  bundle >/dev/null
}

bundle() {
  local jar
  jar=$(ls "$RENAISSANCE_DIR"/target/renaissance-*-"${RENAISSANCE_TAG#v}"*.jar 2>/dev/null | head -1)
  [ -n "$jar" ] || { echo "no Renaissance bundle in $RENAISSANCE_DIR/target: run '$0 build'" >&2; exit 1; }
  echo "$jar"
}

run() {
  local jar jvms=("$@")
  jar=$(bundle)
  [ ${#jvms[@]} -gt 0 ] || jvms=(graalvm hotspot)   # openj9: opt-in, not a target
  mkdir -p "$results"
  local args=() benches
  read -ra benches <<< "${BENCHMARKS//,/ }"
  [ -n "${REPETITIONS:-}" ] && args+=(-r "$REPETITIONS")
  [ -n "${CONFIG:-}" ] && args+=(-c "$CONFIG")
  # One JVM per benchmark, as Renaissance recommends for measurements. (Renaissance 0.16.2 also
  # hangs at exit when one run's benchmarks have different repetition counts: its result
  # writers' sanity check calls System.exit from a shutdown hook.)
  for jvm in "${jvms[@]}"; do
    local home out b
    home=$(jdk_home "$jvm")
    out="$results/$jvm"
    mkdir -p "$out"
    echo "== $jvm: $("$home/bin/java" -version 2>&1 | sed -n 2p)"
    for b in "${benches[@]}"; do
      echo "-- $b"
      "$capped" -m 12G -t 1800 "$home/bin/java" "${JVM_FLAGS[@]}" -jar "$jar" "${args[@]}" \
        --json "$out/$b.json" --csv "$out/$b.csv" "$b" \
        > "$out/$b.log" 2>&1 || echo "   failed: see $out/$b.log"
      # the results are committed: the JDK's and jar's paths without the user's home directory
      sed -i "s|$HOME/|~/|g" "$out/$b.json" "$out/$b.log" 2>/dev/null || true
      grep -E 'failed|Exception' "$out/$b.log" | head -3 || true
    done
  done
  python3 "$here/summarize.py" "$results"
}

case "${1:-all}" in
  build) build ;;
  run) shift; run "$@" ;;
  all) build; run ;;
  *) sed -n '2,15p' "$0"; exit 2 ;;
esac
