#!/usr/bin/env bash
# clean.sh LABEL [env...]: a clean build of the javafx-calculator copy, own compile cache; phase lines
R=$(cd "$(dirname "$0")/../../../../.." && pwd); B=/dev/shm/ocamlj-cbuild; l=$1; shift
rm -rf $B/cache/ocamlj/compiled; cd $B/javafx-calculator && rm -rf _build target
/usr/bin/time -o $B/t-$l.txt -f '%e s wall, %U user, %S sys' env OCAMLJ_TRACE=1 XDG_CACHE_HOME=$B/cache "$@" $R/scripts/capped.sh -m 16G -t 900 $R/bin/ocamlj build > $B/b-$l.log 2>&1 || { echo "$l FAILED"; tail -5 $B/b-$l.log; }
echo "$l: $(cat $B/t-$l.txt); $(grep -o '\[[0-9]* ms\] \(dune done\|ocamljc\|ocamljc done\|main compiled\)' $B/b-$l.log | tr '\n' ' ')"
