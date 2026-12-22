#!/usr/bin/env bash
# Prints the compiled standard library directory (JSTD, default backend/_build/jstd).
# OCAMLJC and OCAMLJC_FLAGS select the compiler and flags, as with stdlib.sh.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
exec python3 "$here/jstd.py"
