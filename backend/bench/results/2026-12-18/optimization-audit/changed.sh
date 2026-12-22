#!/usr/bin/env bash
# changed.sh PASS: benchmarks whose classes differ without the pass, compiled at the same path
. /dev/shm/ocamlj-functors/env.sh >/dev/null
B=backend/bench; W=$out/chg; rm -rf $W; mkdir -p $W/src
h() { (cd $W/o/classes && find . -name '*.class' | sort | xargs md5sum | md5sum | cut -c1-12); }
build() { # build DIR(compiler dir) FILES...
  local d=$1; shift; rm -rf $W/o
  OCAMLJC=$d/ocamljc.exe OCAMLJC_PRIMS=$d/prims.tsv backend/jc.sh $d/std $W/o "$@" >$W/log 2>&1 || { echo FAIL >&2; tail -3 $W/log >&2; }; h; }
names=""
cand=backend/_build/compare/candidate-build
run() { local n=$1; shift; a=$(build $out/audit-$P "$@"); b=$(build $cand "$@"); [ "$a" = "$b" ] || names="$names $n"; }
P=$1
for p in tests/bench/suite/programs/*.ml $B/programs/*.ml; do n=$(basename $p .ml); rm -rf $W/src; mkdir $W/src; cp $B/bench.ml $W/src/; cp $p $W/src/b_$n.ml; run $n $W/src/bench.ml $W/src/b_$n.ml; done
rm -rf $W/src; mkdir $W/src; for u in $(python3 -c "import sys; sys.path.insert(0,'$B'); from awfy.run import OCAML_UNITS; print(' '.join(OCAML_UNITS))" 2>/dev/null); do cp $B/awfy/ocaml/$u.ml $W/src/; done
run awfy $(for u in $(python3 -c "import sys; sys.path.insert(0,'$B'); from awfy.run import OCAML_UNITS; print(' '.join(OCAML_UNITS))"); do echo $W/src/$u.ml; done)
std=$(diff <(cd $out/audit-$P/std/classes && find . -name '*.class' | sort | xargs md5sum) <(cd $cand/std/classes && find . -name '*.class' | sort | xargs md5sum) 2>/dev/null | grep -c '^<')
echo "changed:$names; std classes differing: $std"
