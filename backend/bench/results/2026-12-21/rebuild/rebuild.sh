#!/usr/bin/env bash
# rebuild.sh: rebuilds of the javafx-calculator copy after a clean build: nothing changed, a change to
# the body of the first module of the chain (lexer.ml) and of the last (main.ml); three of each
B=/dev/shm/ocamlj-cbuild; P=$B/javafx-calculator; R=$(cd "$(dirname "$0")/../../../../.." && pwd) # the checkout
build() { # LABEL
  cd $P
  /usr/bin/time -o $B/t-$1.txt -f '%e s wall, %U user, %S sys' env OCAMLJ_TRACE=1 XDG_CACHE_HOME=$B/cache \
    $R/scripts/capped.sh -m 16G -t 900 $R/bin/ocamlj build > $B/b-$1.log 2>&1 || { echo "$1 FAILED"; tail -5 $B/b-$1.log; }
  echo "$1: $(cat $B/t-$1.txt); $(grep -c 'run .*ocamljc.exe -d .*stage' $B/b-$1.log) ocamljc runs; $(grep -o 'compiling [0-9]* units\?' $B/b-$1.log)"
}
cp $P/lib/calc/lexer.ml $B/lexer.ml.orig; cp $P/src/main.ml $B/main.ml.orig
trap 'cp $B/lexer.ml.orig $P/lib/calc/lexer.ml; cp $B/main.ml.orig $P/src/main.ml' EXIT
rm -rf $B/cache/ocamlj/compiled; (cd $P && rm -rf _build target); build warmup >/dev/null
for i in 1 2 3; do
  build noop$i
  cp $B/lexer.ml.orig $P/lib/calc/lexer.ml; echo "let () = ignore $i" >> $P/lib/calc/lexer.ml; build lexer$i
  cp $B/main.ml.orig $P/src/main.ml; echo "let () = ignore $i" >> $P/src/main.ml; build main$i
done
