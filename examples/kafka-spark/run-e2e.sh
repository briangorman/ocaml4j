#!/usr/bin/env bash
# End-to-end test: a Kafka broker in a container (ctr or docker), the OCaml producer, the Spark jobs, the results topic.
#
#   examples/kafka-spark/run-e2e.sh            [COUNT]   (default 5000 events)
#
# Starts a single-node KRaft broker (container ocamlj-kafkaspark, host port $KAFKASPARK_PORT or
# 59392), produces COUNT events with the OCaml producer, which prints the report it expects,
# runs the Spark batch job and the Structured Streaming job over the topic, and checks that
# their results and the revenue messages Spark wrote to the results topic equal the expected
# ones. Then a continuous streaming job (follow) runs while a second wave of events is produced,
# must reach the totals of both waves, and must stop cleanly on SIGTERM. The container is removed
# on exit.
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$here/../.."
source "$root/env.sh" >/dev/null
ctr() { "$root/scripts/container.sh" "$@"; }   # podman, else docker (OCAMLJ_CONTAINER)
count="${1:-5000}"
port="${KAFKASPARK_PORT:-59392}"
name=ocamlj-kafkaspark
export KAFKA_BOOTSTRAP="127.0.0.1:$port"
# Each step is one JVM: Spark in local mode with a 3 GB heap stays well under the cap.
cap() { "$root/scripts/capped.sh" -m 6G -t 900 "$@"; }
work="$(mktemp -d "${TMPDIR:-/tmp}/kafka-spark-e2e.XXXXXX")"
cleanup() { ctr rm -f "$name" >/dev/null 2>&1; rm -rf "$work"; }
trap cleanup EXIT

ctr rm -f "$name" >/dev/null 2>&1
ctr run -d --rm --name "$name" --memory 1500m -p "127.0.0.1:$port:9092" \
  -e KAFKA_NODE_ID=1 -e KAFKA_PROCESS_ROLES=broker,controller \
  -e KAFKA_LISTENERS=PLAINTEXT://:9092,CONTROLLER://:9093 -e KAFKA_ADVERTISED_LISTENERS="PLAINTEXT://$KAFKA_BOOTSTRAP" \
  -e KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER -e KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT \
  -e KAFKA_CONTROLLER_QUORUM_VOTERS=1@localhost:9093 -e KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1 \
  -e KAFKA_HEAP_OPTS=-Xmx512m docker.io/apache/kafka:3.9.0 >/dev/null || { echo "cannot start $name"; exit 1; }
for _ in $(seq 1 60); do ctr logs "$name" 2>&1 | grep -q 'Kafka Server started' && break; sleep 1; done
ctr logs "$name" 2>&1 | grep -q 'Kafka Server started' || { echo "broker did not start"; exit 1; }

cd "$here"
ocamlj() { cap "$root/bin/ocamlj" "$@"; }
ocamlj build || exit 1
topic="clicks-e2e-$$-$(date +%s)"
fail() { echo "kafka-spark e2e: FAIL: $*"; exit 1; }

echo "== produce $count events to $topic"
ocamlj run produce "$topic" "$count" 7 > "$work/expected.txt" || fail "producer"
echo "== Spark job over $topic"
ocamlj run process "$topic" "$topic-revenue" > "$work/spark.txt" || fail "Spark job"
cat "$work/spark.txt" | grep -v '^window'
echo "   ($(grep -c '^window' "$work/spark.txt") window lines)"
diff "$work/expected.txt" "$work/spark.txt" || fail "Spark's report differs from the producer's reference"
grep -q "^events $count " "$work/spark.txt" || fail "Spark did not read $count events"
echo "== Structured Streaming over $topic"
ocamlj run stream "$topic" > "$work/stream.txt" || fail "streaming job"
grep '^batch' "$work/stream.txt"
diff <(grep '^revenue' "$work/expected.txt") <(grep '^revenue' "$work/stream.txt") || fail "streaming totals differ"
[[ $(grep -c '^batch' "$work/stream.txt") -ge $((count / 1000)) ]] || fail "expected at least $((count / 1000)) micro-batches"
echo "== continuous streaming: follow $topic while a second wave of events arrives"
# wait_line FILE LINE SECONDS: until FILE has LINE as a whole line
wait_line() { for _ in $(seq 1 "$3"); do grep -qxF "$2" "$1" && return 0; sleep 1; done; return 1; }
# the expected totals first: two ocamlj runs at once would run two dune builds
expect1="$(ocamlj run expect "$count" 7)" || fail "expect"
expect2="$(ocamlj run expect "$count" 7 2000 8)" || fail "expect"
cap "$root/bin/ocamlj" run follow "$topic" > "$work/follow.txt" 2> "$work/follow.err" &
follow_job=$!
for _ in $(seq 1 120); do grep -q '^following' "$work/follow.err" && break; sleep 1; done
wait_line "$work/follow.txt" "$expect1" 240 || { tail -5 "$work/follow.err"; fail "follow did not reach the first wave's totals"; }
echo "   first wave: $(grep -c '^batch' "$work/follow.txt") micro-batches, totals reached"
ocamlj run produce "$topic" 2000 8 > /dev/null || fail "second producer"
wait_line "$work/follow.txt" "$expect2" 120 || { tail -5 "$work/follow.err"; fail "follow did not pick up the second wave"; }
echo "   second wave picked up: $(grep -c '^batch' "$work/follow.txt") micro-batches in all"
# Send SIGTERM to the application JVM so it stops the query and exits cleanly.
# The compiled entry point is Main. The interpreter also passes the bytecode path.
pkill -TERM -f " (Main|org\.ocaml4j\.launcher\.Main .*) follow $topic\$" || fail "no follow process to stop"
wait "$follow_job" || fail "follow did not exit cleanly after SIGTERM (status $?)"
grep -q "stopped following $topic" "$work/follow.err" || fail "follow did not report stopping"
echo "== results topic $topic-revenue"
ocamlj run results "$topic-revenue" > "$work/results.txt" || fail "results consumer"
cat "$work/results.txt"
diff <(grep '^revenue' "$work/expected.txt") "$work/results.txt" || fail "results topic differs"
echo "kafka-spark e2e: ok"
