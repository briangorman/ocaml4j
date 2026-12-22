#!/usr/bin/env bash
# Dynlink in compiled programs: tests/dynlink-compiled/ built with bin/ocamljc, two
# plugins with ocamljc -shared (the second uses the first), loaded by the program; then the program
# rebuilt with a changed App, which the first plugin's CRCs must refuse. Compares with expected.txt.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(dirname "$here")
src=$root/tests/dynlink-compiled
work=$here/_build/dynlink-test
rm -rf "$work"; mkdir -p "$work"; cp "$src"/*.ml "$work/"
cd "$work"
CAP="$root/scripts/capped.sh -m 6G -t 600"
$CAP "$root/bin/ocamljc" app.ml main.ml -o out
$CAP "$root/bin/ocamljc" -shared -I out plugin.ml -o plugin.cmxs
$CAP "$root/bin/ocamljc" -shared -I out -I plugin.jc plugin2.ml -o plugin2.cmxs
# Typed record classes: the program's, which the first plugin also makes (its copy is the program's
# class, through the plugin loader's parent), and one only the second plugin has
unzip -l plugin.cmxs | grep -q ' TRec1_R3_2\.class$' && test -s out/classes/TRec1_R3_2.class
unzip -l plugin2.cmxs | grep -q ' TRec1_R5_11\.class$' && test ! -e out/classes/TRec1_R5_11.class
{ $CAP out/run plugin.cmxs plugin2.cmxs missing.cmxs plugin.cmxs
  echo "--- the program rebuilt with a changed App"
  echo 'let version = 2' >> app.ml
  $CAP "$root/bin/ocamljc" app.ml main.ml -o out2 >&2
  $CAP out2/run plugin.cmxs; } | sed "s|$work/||g" > actual.txt  # Dynlink makes file names absolute
if diff "$src/expected.txt" actual.txt; then echo "dynlink: ok"; else echo "dynlink: FAILED"; exit 1; fi
