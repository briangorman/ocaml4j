#!/usr/bin/env bash
# Builds and tests the flagship example projects with the ocamlj project tool.
#   examples/run.sh              jdbc-json (H2), netty-http, pet-adoption, jackson, bindgen-tour,
#                                javafx-calculator, kafka-spark (unit tests, no services)
#   examples/run.sh --services   also PostgreSQL and Kafka in containers (podman, else docker), the pet-adoption
#                                and kafka-spark end-to-end scripts, the kafka-spark cluster test,
#                                and uberjars in a clean JRE container
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$here/.."
source "$root/env.sh" >/dev/null
cap() { "$root/scripts/capped.sh" -m 8G -t 900 "$@"; }
ctr() { "$root/scripts/container.sh" "$@"; }   # podman, else docker (OCAMLJ_CONTAINER)
failed=0
t() { local dir=$1; shift; echo "== $dir $*"; (cd "$here/$dir" && cap "$root/bin/ocamlj" test "$@") || failed=$((failed+1)); }

t jdbc-json
t netty-http
t pet-adoption
t jackson
t bindgen-tour
t javafx-calculator      # engine unit tests + UI smoke test on JavaFX 26's headless platform
t zarith-java
# M10: an OCaml library published to ~/.m2, used by an OCaml project and by a plain Java project
echo "== textstats (ocamlj deploy) -> textstats-consumer, textstats-java (mvn test)"
# a 0.1.0-SNAPSHOT: textstats-consumer's lockfile records it without a checksum, as the jar changes with the compiler
(cd "$here/textstats" && OCAMLJ_BACKEND= cap "$root/bin/ocamlj" deploy) || failed=$((failed+1))
(cd "$here/textstats-consumer" && cap "$root/bin/ocamlj" run | grep -q 'palindrome true') || failed=$((failed+1))
(cd "$here/textstats-java" && cap mvn -o -q test) || failed=$((failed+1))
# M13: an OCaml module with a facade generated from its signature, used by a plain Java project
echo "== shapes (ocamlj deploy, [java] module) -> shapes-java (mvn test)"
(cd "$here/shapes" && cap "$root/bin/ocamlj" deploy) || failed=$((failed+1))
(cd "$here/shapes-java" && cap mvn -o -q test) || failed=$((failed+1))
echo "== maven-build (ocaml4j-maven-plugin: mvn verify)"
(cd "$here/maven-build" && cap mvn -o -q verify -Docamlj.home="$root") || failed=$((failed+1))
t zarith-capi
t kafka-spark            # Spark local mode, no broker

if [[ "${1:-}" == "--services" ]]; then
  ctr run -d --rm --name ocamlj-ex-pg --memory 1g -e POSTGRES_PASSWORD=ocamlj -p 127.0.0.1:55432:5432 \
    docker.io/library/postgres:16-alpine >/dev/null
  ctr run -d --rm --name ocamlj-ex-kafka --memory 1500m -p 127.0.0.1:59092:9092 \
    -e KAFKA_NODE_ID=1 -e KAFKA_PROCESS_ROLES=broker,controller \
    -e KAFKA_LISTENERS=PLAINTEXT://:9092,CONTROLLER://:9093 -e KAFKA_ADVERTISED_LISTENERS=PLAINTEXT://127.0.0.1:59092 \
    -e KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER -e KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT \
    -e KAFKA_CONTROLLER_QUORUM_VOTERS=1@localhost:9093 -e KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1 \
    -e KAFKA_HEAP_OPTS=-Xmx512m docker.io/apache/kafka:3.9.0 >/dev/null
  trap 'ctr stop ocamlj-ex-pg ocamlj-ex-kafka >/dev/null 2>&1' EXIT
  for _ in $(seq 1 60); do ctr exec ocamlj-ex-pg pg_isready -U postgres >/dev/null 2>&1 && break; sleep 1; done
  for _ in $(seq 1 60); do ctr logs ocamlj-ex-kafka 2>&1 | grep -q 'Kafka Server started' && break; sleep 1; done
  DB_URL=jdbc:postgresql://127.0.0.1:55432/postgres DB_USER=postgres DB_PASSWORD=ocamlj t jdbc-json
  KAFKA_BOOTSTRAP=127.0.0.1:59092 t kafka
  echo "== pet-adoption end to end (own PostgreSQL: ocamlj-petsite-pg, port 55433; ocamlj run, uberjar)"
  "$here/pet-adoption/e2e.sh" || failed=$((failed+1))
  echo "== kafka-spark end to end (own broker: ocamlj-kafkaspark, port 59392)"
  "$here/kafka-spark/run-e2e.sh" || failed=$((failed+1))
  echo "== kafka-spark on separate executor JVMs (local-cluster)"
  "$here/kafka-spark/run-cluster.sh" || failed=$((failed+1))
  echo "== uberjars in a clean JRE container"
  for p in jdbc-json kafka zarith-capi javafx-calculator; do
    (cd "$here/$p" && cap "$root/bin/ocamlj" uberjar) || failed=$((failed+1))
  done
  # The JRE image is Linux: on another host (macOS), the jars that carry the host's native code
  # (zarith's stub library, JavaFX's libraries) run on the host's JRE instead.
  native_in_container=true; [[ "$(uname -s)" == Linux ]] || native_in_container=false
  ctr run --rm --memory 2g -v "$here/jdbc-json/target:/app:ro,Z" docker.io/library/eclipse-temurin:25-jre \
    java -Xmx1g -jar /app/jdbc-json-0.1.0-standalone.jar | grep -q '"database": "H2"' || failed=$((failed+1))
  ctr run --rm --memory 2g --network host -e KAFKA_BOOTSTRAP=127.0.0.1:59092 -v "$here/kafka/target:/app:ro,Z" \
    docker.io/library/eclipse-temurin:25-jre java -Xmx1g -jar /app/kafka-0.1.0-standalone.jar \
    | grep -q 'consumed 1000 events' || failed=$((failed+1))
  # zarith's stub library is bundled; libgmp must be installed in the image (it is in temurin)
  if ! $native_in_container; then
    (cd /; cap java -Xmx1g -jar "$here/zarith-capi/target/zarith-capi-0.1.0-standalone.jar") \
      | grep -q 'marshal round trip: true' || failed=$((failed+1))
  else ctr run --rm --memory 2g -v "$here/zarith-capi/target:/app:ro,Z" docker.io/library/eclipse-temurin:25-jre \
    java -Xmx1g -jar /app/zarith-capi-0.1.0-standalone.jar | grep -q 'marshal round trip: true' || failed=$((failed+1))
  fi
  # JavaFX bundles its native code; Pango/FreeType come from the system (apt needs network)
  if ! $native_in_container; then
    (cd /; cap java -Xmx1g -jar "$here/javafx-calculator/target/javafx-calculator-0.1.0-standalone.jar" --smoke) \
      | grep -q 'UI smoke test: .* 0 failed' || failed=$((failed+1))
  else ctr run --rm --memory 2g -v "$here/javafx-calculator/target:/app:ro,Z" docker.io/library/eclipse-temurin:25-jre \
    bash -c 'apt-get update -qq >/dev/null && apt-get install -y -qq --no-install-recommends libpangoft2-1.0-0 >/dev/null 2>&1;
             java -Xmx1g -jar /app/javafx-calculator-0.1.0-standalone.jar --smoke' \
    | grep -q 'UI smoke test: .* 0 failed' || failed=$((failed+1))
  fi
fi
echo "examples: $failed failed"
exit $((failed > 0))
