#!/usr/bin/env bash
# audit.sh PASS...: for each, a baseline without that optimization (OCAMLJC_OFF), measured against
# the normal build with compare.py (HotSpot). Results in $out/audit-results/PASS.{txt,csv}
. /dev/shm/ocamlj-functors/env.sh
R=$out/audit-results; mkdir -p $R
J=$out/audit/backend/_build/default/ocamljc.exe
for p in "$@"; do
  d=$out/audit-$p; rm -rf $d; mkdir -p $d
  printf '#!/bin/sh\nOCAMLJC_OFF=%s exec %s "$@"\n' "$p" "$J" > $d/ocamljc.exe; chmod +x $d/ocamljc.exe
  cp core/target/ocaml4j-core-$(<core/target/classes/META-INF/ocaml4j/version).jar $d/core.jar; cp backend/_build/prims.tsv $d/prims.tsv
  s=$SECONDS
  if ! OCAMLJC=$d/ocamljc.exe JSTD=$d/stdb backend/jstd.sh > $d/jstd.log 2>&1; then echo "$p: stdlib FAILED"; tail -3 $d/jstd.log; continue; fi
  ln -s "$(tail -1 $d/jstd.log)" $d/std
  rm -rf backend/_build/compare/*
  python3 backend/bench/compare.py --base $d --only suite,awfy --vms hotspot --forks 3 --iters 40 --csv $R/$p.csv > $R/$p.txt 2>&1
  r=$?; c=$(/dev/shm/ocamlj-functors/changed.sh $p 2>&1 | tail -1); echo "$p exit=$r $((SECONDS-s))s: $(grep 'geometric' $R/$p.txt | tr '\n' ' ') $(grep -c '\*' $R/$p.txt) apart; $c"
done
