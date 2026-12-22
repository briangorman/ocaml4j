#!/usr/bin/env bash
# Cluster test: Spark's local-cluster master runs the executors in separate JVMs, which have no
# OCaml program loaded; OCamlFunctions starts the program in each executor on first use.
#
#   examples/kafka-spark/run-cluster.sh
#
# For each backend (compiled by ocamljc, the default, then interpreted):
# 1. ocamlj test with SPARK_TEST_MASTER=local-cluster[2,1,1536]. Compiled, the executors find the
#    program's classes on the driver's class path; interpreted, the driver ships its bytecode file
#    with SparkContext.addFile.
# 2. the uberjar, java -jar ... check, on the same master: the executors have the jar on their
#    class path, with the compiled program's classes or the resource ocaml/program.byte.
# Each must report results equal to the reference, and each executor JVM must have started the
# program. local-cluster needs SPARK_HOME for the worker's launch command (its jars directory is
# empty here: the executors get the driver's class path through spark.executor.extraClassPath).
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$here/../.."
source "$root/env.sh" >/dev/null
master='local-cluster[2,1,1536]'
# driver (3 GB heap) + 2 executors (1.5 GB each) + the Spark master and worker in the driver's JVM
cap() { "$root/scripts/capped.sh" -m 12G -t 1200 "$@"; }
work="$(mktemp -d "${TMPDIR:-/tmp}/kafka-spark-cluster.XXXXXX")"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/spark-home/jars"
export SPARK_HOME="$work/spark-home" SPARK_SCALA_VERSION=2.13
fail() { echo "kafka-spark cluster: FAIL: $*"; exit 1; }
# started_in_executors NAME: every executor JVM of the last application started program NAME
started_in_executors() {
  local app n
  app="$(ls -td "$SPARK_HOME"/work/app-* | head -1)"
  n="$(cat "$app"/*/stderr | grep -c "ocaml-spark: started the OCaml program in executor JVM .* ($1)")"
  echo "   $n executor JVMs started the OCaml program ($1)"
  [[ $n -ge 2 ]]
}

cd "$here"
for backend in compiled interpreter; do
  export OCAMLJ_BACKEND=$backend
  if [[ $backend == compiled ]]; then test_name=compiled; jar_name=compiled
  else test_name=test_spark.bc; jar_name='ocaml-spark-program.*'; fi

  echo "== $backend: ocamlj test on $master"
  SPARK_TEST_MASTER="$master" cap "$root/bin/ocamlj" test 2>&1 | grep -v '^ocamlj: bindings\|WARN\|^\s*at ' | tail -5
  [[ ${PIPESTATUS[0]} -eq 0 ]] || fail "$backend: ocamlj test"
  started_in_executors "$test_name" || fail "$backend: the executors did not start the test program"

  echo "== $backend: uberjar on $master"
  cap "$root/bin/ocamlj" uberjar > "$work/uberjar.log" 2>&1 || { tail -5 "$work/uberjar.log"; fail "$backend: uberjar"; }
  jar="$(ls -t "$here"/target/*-standalone.jar | head -1)"
  SPARK_MASTER="$master" cap java -Xmx3g -jar "$jar" check 3000 > "$work/check.txt" 2> "$work/check.err" \
    || { grep -v '^\s*at ' "$work/check.err" | tail -8; fail "$backend: uberjar check"; }
  cat "$work/check.txt"
  grep -q 'equal to the reference' "$work/check.txt" || fail "$backend: uberjar check"
  started_in_executors "$jar_name" || fail "$backend: the executors did not start the uberjar's program"
done
echo "kafka-spark cluster: ok"
