#!/usr/bin/env bash
# Runs a container command with podman, or docker where podman is not installed (Docker Desktop,
# colima, ...). OCAMLJ_CONTAINER chooses one explicitly. The examples' service tests use only
# commands both share (run, exec, logs, stop, rm).
#
#   scripts/container.sh run --rm docker.io/library/eclipse-temurin:25-jre java -version
set -euo pipefail
engine="${OCAMLJ_CONTAINER:-}"
if [[ -z "$engine" ]]; then
  for e in podman docker; do
    if command -v "$e" >/dev/null; then engine=$e; break; fi
  done
fi
[[ -n "$engine" ]] || { echo "container.sh: neither podman nor docker is installed (set OCAMLJ_CONTAINER)" >&2; exit 127; }
exec "$engine" "$@"
