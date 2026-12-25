#!/usr/bin/env bash
# Installed under backend/_build/selfhost/jvm3 in the archive.
set -eu
sdk=$(cd "$(dirname "$0")/../../../.." && pwd)
selfhost=$sdk/backend/_build/selfhost
exec java ${OCAMLJ_JAVA_OPTS:--Xmx4g} --sun-misc-unsafe-memory-access=allow \
  --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED --add-exports=java.base/jdk.internal.access=ALL-UNNAMED \
  --enable-native-access=ALL-UNNAMED -cp "$selfhost/ocamljc.jar:$selfhost/jstd/classes:$sdk/launcher/target/lib/*" Main "$@"
