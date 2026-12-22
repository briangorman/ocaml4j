#!/usr/bin/env bash
# End-to-end test: PostgreSQL in a container (ctr or docker), the server under `ocamlj run`, the REST API exercised
# with curl, then the uberjar under plain `java -jar` against the same database. Cleans up after
# itself (server processes and the container), also on failure or Ctrl-C.
#
#   examples/pet-adoption/e2e.sh
#
# Ports: PG_PORT (default 55433) for PostgreSQL, APP_PORT (default 58433) and APP_PORT+1 for the servers.
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$here/../.."
source "$root/env.sh" >/dev/null
cap() { "$root/scripts/capped.sh" "$@"; }
ctr() { "$root/scripts/container.sh" "$@"; }   # podman, else docker (OCAMLJ_CONTAINER)

container=ocamlj-petsite-pg
pg_port=${PG_PORT:-55433}
port=${APP_PORT:-58433}
jar_port=$((port + 1))
logdir=$(mktemp -d "${TMPDIR:-/tmp}/petsite-e2e.XXXXXX")
failed=0; passed=0

# The PID listening on a TCP port (the JVM, whichever wrapper started it).
# (ss on Linux; lsof where there is no ss, macOS)
port_pid() {
  if command -v ss >/dev/null; then ss -ltnpH "sport = :$1" 2>/dev/null | grep -o 'pid=[0-9]*' | head -1 | cut -d= -f2
  else lsof -nP -iTCP:"$1" -sTCP:LISTEN -t 2>/dev/null | head -1; fi
}
port_busy() {
  if command -v ss >/dev/null; then ss -ltnH "sport = :$1" | grep -q .
  else lsof -nP -iTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1; fi
}
stop_port() {  # SIGTERM, wait up to 10 s for the JVM to exit, then SIGKILL
  local p; p=$(port_pid "$1"); [[ -n "$p" ]] || return 0
  kill "$p" 2>/dev/null
  for _ in $(seq 1 50); do kill -0 "$p" 2>/dev/null || return 0; sleep 0.2; done
  kill -9 "$p" 2>/dev/null; true
}
cleanup() {
  stop_port "$port"; stop_port "$jar_port"
  ctr stop -t 2 "$container" >/dev/null 2>&1
  rm -rf "$logdir"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

for p in "$port" "$jar_port"; do
  if port_busy "$p"; then echo "port $p is in use"; exit 1; fi
done

echo "== build (unit tests and uberjar)"
(cd "$here" && cap -m 6G -t 900 "$root/bin/ocamlj" test) || exit 1
(cd "$here" && cap -m 6G -t 900 "$root/bin/ocamlj" uberjar) || exit 1
jar=$(ls "$here"/target/pet-adoption-*-standalone.jar | head -1)

echo "== PostgreSQL in a container ($container, 127.0.0.1:$pg_port)"
ctr rm -f "$container" >/dev/null 2>&1
ctr run -d --rm --name "$container" --memory 1g -e POSTGRES_PASSWORD=petsite \
  -p 127.0.0.1:"$pg_port":5432 docker.io/library/postgres:16-alpine >/dev/null || exit 1
# over TCP: during initdb the entrypoint's temporary server listens on the Unix socket only
for _ in $(seq 1 60); do ctr exec "$container" pg_isready -q -h 127.0.0.1 -U postgres && break; sleep 1; done
export DB_URL=jdbc:postgresql://127.0.0.1:$pg_port/postgres DB_USER=postgres DB_PASSWORD=petsite
psql() { ctr exec "$container" psql -U postgres -tAc "$1"; }

wait_up() {  # port, log
  for _ in $(seq 1 120); do
    curl -sf "http://127.0.0.1:$1/api/health" >/dev/null && return 0
    sleep 1
  done
  echo "server on port $1 did not start:"; cat "$2"; exit 1
}

# expect NAME STATUS METHOD PATH [BODY] [GREP-PATTERN...]: checks the status code and that
# the body contains each pattern (fixed strings). The body is left in $body.
body=""
expect() {
  local name=$1 want=$2 meth=$3 path=$4 data=${5:-} code; shift 5 2>/dev/null || shift $#
  local args=(-s -o "$logdir/body" -w '%{http_code}' -X "$meth" "http://127.0.0.1:$base_port$path")
  [[ -n "$data" ]] && args+=(-H 'Content-Type: application/json' --data-binary "$data")
  code=$(curl "${args[@]}"); body=$(cat "$logdir/body")
  local ok=1
  [[ "$code" == "$want" ]] || ok=0
  for pat in "$@"; do grep -qF -- "$pat" <<<"$body" || ok=0; done
  if (( ok )); then passed=$((passed + 1)); else
    failed=$((failed + 1)); echo "FAILED: $name: got $code $body"
  fi
}
json_id() { grep -o '"id":[0-9]*' <<<"$body" | head -1 | cut -d: -f2; }

echo "== server under ocamlj run (port $port)"
(cd "$here" && PORT=$port cap -m 4G -t 900 "$root/bin/ocamlj" run >"$logdir/server.log" 2>&1 &)
wait_up "$port" "$logdir/server.log"
grep -q 'seeded 5 pets' "$logdir/server.log" || { failed=$((failed + 1)); echo "FAILED: schema/seed"; }
base_port=$port

expect "front page"        200 GET  /              "" '<title>Pet adoption</title>' "fetch('/api/pets?'"
expect "list pets"         200 GET  /api/pets      "" '"name":"Biscuit"' '"name":"Ziggy"'
[[ $(grep -o '"id":' <<<"$body" | wc -l) -eq 5 ]] || { failed=$((failed + 1)); echo "FAILED: 5 seeded pets"; }
expect "filter species"    200 GET  "/api/pets?species=cat"            "" '"name":"Miso"' '"name":"Ziggy"'
grep -q '"species":"dog"' <<<"$body" && { failed=$((failed + 1)); echo "FAILED: species filter"; }
expect "filter both"       200 GET  "/api/pets?species=dog&status=adopted" "" '[]'
expect "bad status filter" 400 GET  "/api/pets?status=lost"            "" '"error"'
expect "get pet"           200 GET  /api/pets/1    "" '"id":1' '"breed":"Beagle"' '"status":"available"'
expect "missing pet"       404 GET  /api/pets/999  "" '"error":"no such pet"'
expect "create pet"        201 POST /api/pets '{"name":"Kiwi","species":"Bird","breed":"Budgie","age":1,"description":"Sings at dawn."}' \
  '"name":"Kiwi"' '"species":"bird"' '"status":"available"'
kiwi=$(json_id)
expect "create pet invalid" 400 POST /api/pets '{"name":"","species":"dog","age":-1}' \
  '"field":"name"' '"field":"age"'
expect "apply"             201 POST /api/pets/2/applications \
  '{"applicant_name":"Ada Lovelace","email":"Ada@Example.org","message":"Sunny window, quiet flat."}' \
  '"pet_id":2' '"email":"ada@example.org"' '"status":"pending"' '"created_at":"20'
ada=$(json_id)
expect "apply 2"           201 POST /api/pets/2/applications '{"applicant_name":"Bob","email":"bob@example.org"}' '"status":"pending"'
bob=$(json_id)
expect "apply 3"           201 POST /api/pets/2/applications '{"applicant_name":"Cy","email":"cy@example.org"}' '"status":"pending"'
cy=$(json_id)
expect "apply invalid"     400 POST /api/pets/2/applications '{"applicant_name":"  ","email":"not-an-email","message":7}' \
  '"error":"validation failed"' '"field":"applicant_name"' '"field":"email"' '"field":"message"'
expect "apply not JSON"    400 POST /api/pets/2/applications '{"applicant_name":' '"is not valid JSON"'
expect "apply missing pet" 404 POST /api/pets/999/applications '{"applicant_name":"A","email":"a@b.co"}' '"no such pet"'
expect "list applications" 200 GET  /api/pets/2/applications "" '"applicant_name":"Ada Lovelace"' '"applicant_name":"Bob"'
expect "applications of missing pet" 404 GET /api/pets/999/applications "" '"no such pet"'
expect "method not allowed" 405 DELETE /api/pets/1 "" '"error"'

# Two approvals for the same pet at the same time: exactly one wins (row lock on the pet).
for id in "$ada" "$bob"; do
  curl -s -o /dev/null -w '%{http_code}\n' -X POST "http://127.0.0.1:$port/api/applications/$id/approve" &
done >"$logdir/race"
wait
if [[ $(sort "$logdir/race" | tr '\n' ' ') == "200 409 " ]]; then passed=$((passed + 1)); else
  failed=$((failed + 1)); echo "FAILED: concurrent approvals: $(tr '\n' ' ' <"$logdir/race")"; fi
expect "pet adopted"       200 GET  /api/pets/2    "" '"status":"adopted"'
expect "one approved"      200 GET  /api/pets/2/applications "" '"status":"approved"' '"status":"rejected"'
[[ $(grep -o '"status":"approved"' <<<"$body" | wc -l) -eq 1 && $(grep -o '"status":"rejected"' <<<"$body" | wc -l) -eq 2 ]] \
  || { failed=$((failed + 1)); echo "FAILED: one approved, two rejected: $body"; }
expect "approve rejected"  409 POST "/api/applications/$cy/approve" "" '"application is not pending"'
expect "apply adopted pet" 409 POST /api/pets/2/applications '{"applicant_name":"Dee","email":"dee@example.org"}' 'already been adopted'
expect "approve missing"   404 POST /api/applications/9999/approve "" '"no such application"'
expect "filter adopted"    200 GET  "/api/pets?status=adopted" "" '"name":"Miso"'
# the database agrees
[[ $(psql "SELECT status FROM pet WHERE id = 2") == adopted &&
   $(psql "SELECT string_agg(status, ',' ORDER BY id) FROM adoption_application WHERE pet_id = 2") =~ ^(approved,rejected,rejected|rejected,approved,rejected)$ ]] \
  && passed=$((passed + 1)) || { failed=$((failed + 1)); echo "FAILED: database state"; }
# a burst of parallel requests (the handlers run on 8 threads sharing the connection pool)
seq 1 64 | xargs -P 16 -I{} curl -s -o /dev/null -w '%{http_code}\n' "http://127.0.0.1:$port/api/pets/{}" >"$logdir/burst"
[[ $(grep -c '^200$' "$logdir/burst") == 6 && $(grep -c '^404$' "$logdir/burst") == 58 ]] \
  && passed=$((passed + 1)) || { failed=$((failed + 1)); echo "FAILED: burst: $(sort "$logdir/burst" | uniq -c | tr '\n' ' ')"; }
stop_port "$port"
# access-log lines written by concurrent handler threads are whole lines
bad=$(grep -E '(GET|POST|DELETE) ' "$logdir/server.log" | grep -cvE '^(GET|POST|DELETE) /[^ ]* -> [0-9]{3} \([0-9.]+ ms\)$')
[[ $bad == 0 ]] && passed=$((passed + 1)) || { failed=$((failed + 1)); echo "FAILED: $bad garbled access-log lines"; }

echo "== uberjar under java -jar (port $jar_port): $(basename "$jar")"
PORT=$jar_port cap -m 3G -t 300 java -Xmx1g -jar "$jar" >"$logdir/jar.log" 2>&1 &
wait_up "$jar_port" "$logdir/jar.log"
grep -q 'seeded' "$logdir/jar.log" && { failed=$((failed + 1)); echo "FAILED: existing data was re-seeded"; }
base_port=$jar_port
expect "jar: front page"   200 GET  /              "" '<title>Pet adoption</title>'
expect "jar: pets"         200 GET  "/api/pets?species=bird" "" "\"id\":$kiwi" '"name":"Kiwi"'
expect "jar: apply"        201 POST "/api/pets/$kiwi/applications" '{"applicant_name":"Eve","email":"eve@example.org"}' '"status":"pending"'
expect "jar: approve"      200 POST "/api/applications/$(json_id)/approve" "" '"status":"approved"'
stop_port "$jar_port"

if (( failed > 0 )); then
  echo "--- server log"; tail -20 "$logdir/server.log"; echo "--- jar log"; tail -20 "$logdir/jar.log"
fi
echo "pet-adoption e2e: $passed passed, $failed failed"
exit $((failed > 0))
