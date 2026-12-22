#!/usr/bin/env bash
# cascade.sh BASE (run from the checkout, after rebuild.sh made the copy): four edits that change lexer.ml's .cmi (strings of new lengths: every importer recompiles)
R=$(cd "$(dirname "$0")/../../../../.." && pwd); B=/dev/shm/ocamlj-cbuild; P=$B/javafx-calculator; cd $P && cp lib/calc/lexer.ml $B/lexer.keep
b() { /usr/bin/time -f "%e" env XDG_CACHE_HOME=$B/cache $R/scripts/capped.sh -m 16G -t 300 $R/bin/ocamlj build 2>&1 | tail -1; }
b >/dev/null
out=""
for i in 1 2 3 4; do cp $B/lexer.keep lib/calc/lexer.ml; z=$(printf 'z%.0s' $(seq 1 $(( $1 + i )))); sed -i "s/\"end of input\"/\"end of input $z\"/" lib/calc/lexer.ml; out="$out $(b)"; done
cp $B/lexer.keep lib/calc/lexer.ml; b >/dev/null; echo "$out"
