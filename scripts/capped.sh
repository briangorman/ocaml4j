#!/usr/bin/env bash
# Runs a command in its own systemd scope with a memory cap, so that a runaway
# process is killed alone instead of taking down the terminal (tmux pane) it
# was started from.
#
#   scripts/capped.sh [-m 6G] [-t 1800] command args...
#
# -m  memory cap for the whole command tree (default $OCAMLJ_TEST_MEMORY or 6G)
# -t  wall-clock limit in seconds (default 1800)
set -euo pipefail
mem="${OCAMLJ_TEST_MEMORY:-6G}"
limit=1800
while getopts "m:t:" o; do
  case "$o" in
    m) mem="$OPTARG" ;;
    t) limit="$OPTARG" ;;
    *) exit 2 ;;
  esac
done
shift $((OPTIND - 1))
[[ $# -gt 0 ]] || { echo "usage: scripts/capped.sh [-m MEM] [-t SECONDS] command..." >&2; exit 2; }
if command -v systemd-run >/dev/null && systemd-run --user --scope --quiet true 2>/dev/null; then
  exec systemd-run --user --scope --quiet --collect \
    -p MemoryMax="$mem" -p MemorySwapMax=0 -p OOMPolicy=continue -p RuntimeMaxSec="$limit" \
    -- "$@"
fi
# No systemd user manager (macOS, containers): no hard memory cap is possible here, so cap the
# JVM heap that bin/ocamlj uses at half the requested limit and enforce the time limit.
# (said only on a terminal: the command's own stderr is often compared or parsed)
[[ ! -t 2 ]] || echo "capped.sh: systemd-run unavailable: time limit and JVM heap cap only" >&2
case "$mem" in
  *G) export OCAMLJ_HEAP="${OCAMLJ_HEAP:-$(( ${mem%G} * 512 ))m}" ;;
  *M) export OCAMLJ_HEAP="${OCAMLJ_HEAP:-$(( ${mem%M} / 2 ))m}" ;;
esac
for t in timeout gtimeout; do
  if command -v "$t" >/dev/null; then exec "$t" "$limit" "$@"; fi
done
# Portable watchdog (macOS has no timeout(1) without coreutils): run the command, kill it when the
# limit passes. The watchdog must not hold the command's output open (a pipe into `tail` would
# wait for it) and must not outlive the command, so it gets no stdio and kills its own sleep.
# <&0: without job control bash gives a background command /dev/null as its stdin
"$@" <&0 &
child=$!
(
  trap 'kill "$s" 2>/dev/null; exit 0' TERM
  sleep "$limit" & s=$!
  wait "$s"
  kill -TERM "$child" 2>/dev/null || exit 0
  sleep 5 & s=$!
  wait "$s"
  kill -KILL "$child" 2>/dev/null
) </dev/null >/dev/null 2>/dev/null &
watchdog=$!
trap 'kill -TERM "$child" 2>/dev/null' INT TERM
status=0
wait "$child" || status=$?
pkill -P "$watchdog" 2>/dev/null || true
kill "$watchdog" 2>/dev/null || true
exit "$status"
