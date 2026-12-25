#!/usr/bin/env bash
# measure_sizes.sh ROOT JSTD LABEL: deployed bytes, class counts, a clean standard library build,
# AWFY's and the bench suite's outputs, and startup of a small program, for one build. Results go
# to $OUT/sizes-LABEL (OUT defaults to a fresh temporary directory).
set -euo pipefail
root=$1 std_dir=$2 label=$3
cd "$root"
source env.sh
res=${OUT:-$(mktemp -d)}/sizes-$label
rm -rf "$res"; mkdir -p "$res"
core=core/target/ocaml4j-core-$(<core/target/classes/META-INF/ocaml4j/version).jar
corecp=$(backend/corecp.sh)
row() { printf '%s,%s,%s\n' "$label" "$1" "$2" | tee -a "$res/sizes.csv"; }
row core_jar_bytes "$(stat -c %s $core)"
row core_classes "$(unzip -l $core | grep -c '\.class$')"
row core_trec_classes "$(unzip -l $core | grep -c 'TRec')"
row prims_bytes "$(stat -c %s backend/_build/prims.tsv)"
# a clean standard library: a fresh JSTD, so nothing is reused
start=$(date +%s.%N)
JSTD=$res/jstd backend/jstd.sh > "$res/jstd.path"
row jstd_build_seconds "$(echo "$(date +%s.%N) - $start" | bc)"
std=$(cat "$res/jstd.path")
classes_bytes() { find "$1" -name '*.class' -printf '%s\n' | awk '{s+=$1} END {print s+0}'; }
jar_bytes() { (cd "$1" && jar cf "$res/tmp.jar" .) && stat -c %s "$res/tmp.jar"; }
row jstd_class_bytes "$(classes_bytes "$std/classes")"
row jstd_jar_bytes "$(jar_bytes "$std/classes")"
row jstd_layout_classes "$(find "$std/classes" -name 'TRec*' | wc -l)"
row jstd_layout_jar_bytes "$( (cd "$std/classes" && ls TRec* >/dev/null 2>&1 && jar cf "$res/l.jar" TRec* && stat -c %s "$res/l.jar") || echo 0)"
# AWFY and every program of the bench suite, each compiled as compare.py does
mkdir -p "$res/awfy"
units=$(python3 - <<'PY'
import sys; sys.path.insert(0, 'backend/bench')
from awfy.run import OCAML_UNITS
print(' '.join(OCAML_UNITS))
PY
)
for u in $units; do cp "backend/bench/awfy/ocaml/$u.ml" "$res/awfy/"; done
start=$(date +%s.%N)
(cd "$res/awfy" && "$root/backend/jc.sh" "$std" jvm $(for u in $units; do echo $u.ml; done) > /dev/null)
row awfy_compile_seconds "$(echo "$(date +%s.%N) - $start" | bc)"
row awfy_class_bytes "$(classes_bytes "$res/awfy/jvm/classes")"
row awfy_jar_bytes "$(jar_bytes "$res/awfy/jvm/classes")"
row awfy_layout_classes "$(find "$res/awfy/jvm/classes" -name 'TRec*' | wc -l)"
total=0 layouts=0 n=0
for p in tests/bench/suite/programs/*.ml backend/bench/programs/*.ml; do
  [[ -f $p ]] || continue
  d=$res/suite/$(basename "$p" .ml); mkdir -p "$d"
  cp backend/bench/bench.ml "$d/"; cp "$p" "$d/b_$(basename "$p")"
  (cd "$d" && "$root/backend/jc.sh" "$std" jvm bench.ml "b_$(basename "$p")" > /dev/null 2>&1) || continue
  total=$((total + $(classes_bytes "$d/jvm/classes"))); layouts=$((layouts + $(find "$d/jvm/classes" -name 'TRec*' | wc -l))); n=$((n+1))
done
row suite_programs "$n"
row suite_class_bytes "$total"
row suite_layout_classes "$layouts"
# startup: a program that makes and reads typed records, fresh JVMs, median of 11
mkdir -p "$res/hello"
cat > "$res/hello/hello.ml" <<'ML'
type t = { mutable n : int; mutable s : string }
let () = let r = { n = Sys.opaque_identity 1; s = "x" } in r.n <- r.n + 1; Printf.printf "%d %s\n" r.n r.s
ML
(cd "$res/hello" && "$root/backend/jc.sh" "$std" jvm hello.ml > /dev/null)
for vm in graal hotspot; do
  if [[ $vm == hotspot ]]; then java=$HOME/.local/opt/jdk-25.0.5.1+2/bin/java; else java=$JAVA_HOME/bin/java; fi
  run=("$java" -Xshare:auto --enable-native-access=ALL-UNNAMED --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED
       --add-exports=java.base/jdk.internal.access=ALL-UNNAMED -cp "$corecp:$std/classes:$res/hello/jvm/classes" Main)
  times=()
  for i in $(seq 11); do
    s=$(date +%s%N); scripts/capped.sh -m 2G -t 60 "${run[@]}" > /dev/null; e=$(date +%s%N)
    times+=($(( (e - s) / 1000000 )))
  done
  row "startup_ms_$vm" "$(printf '%s\n' "${times[@]}" | sort -n | sed -n 6p)"
  row "classes_loaded_$vm" "$(scripts/capped.sh -m 2G -t 60 "${run[0]}" -Xlog:class+load:file=$res/load-$vm.log "${run[@]:1}" > /dev/null; grep -c 'source:' $res/load-$vm.log)"
  row "core_classes_loaded_$vm" "$(grep -c 'org.ocaml4j' $res/load-$vm.log)"
done
rm -f "$res/tmp.jar" "$res/l.jar"
