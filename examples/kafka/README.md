# Kafka from OCaml

A producer and consumer over `kafka-clients`, written with generated Java bindings.
The producer passes an OCaml function directly to `producer#!send` as Kafka's completion callback.

Start a single-node broker (KRaft, no ZooKeeper):

```sh
podman run -d --rm --name kafka -p 127.0.0.1:9092:9092 \
  -e KAFKA_NODE_ID=1 -e KAFKA_PROCESS_ROLES=broker,controller \
  -e KAFKA_LISTENERS=PLAINTEXT://:9092,CONTROLLER://:9093 \
  -e KAFKA_ADVERTISED_LISTENERS=PLAINTEXT://127.0.0.1:9092 \
  -e KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER \
  -e KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT \
  -e KAFKA_CONTROLLER_QUORUM_VOTERS=1@localhost:9093 \
  -e KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1 docker.io/apache/kafka:3.9.0
```

Then `ocamlj run` (produces 1000 events and consumes them back) and `ocamlj test`.
