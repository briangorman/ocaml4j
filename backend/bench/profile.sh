#!/usr/bin/env bash
# After bench/run.py and awfy/run.py, record compiled OCaml on both target VMs.
# Usage: backend/bench/profile.sh OUT [benchmark ...]
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
cd "$root"
out=${1:?give a directory for flight recordings}
shift
mkdir -p "$out"
cp="$(backend/corecp.sh):$(backend/jstd.sh)/classes"
# Read the same inner counts and iteration sizes as the timing suite.
cases=()
while IFS= read -r spec; do cases+=("$spec"); done < <(PYTHONPATH="$here" python3 - <<'PY'
from awfy.run import BENCHMARKS
for name, inner in BENCHMARKS.items():
    print(name, inner)
PY
)
cases+=("polylist 150" "mapfunctor 24" "hashtbl 50" "jsoncli 450" "objects 180" "knucleotide 12")
for requested in "$@"; do
    found=false
    for spec in "${cases[@]}"; do
        if [[ ${spec%% *} == "$requested" ]]; then found=true; break; fi
    done
    if ! "$found"; then echo "Unknown workload: $requested" >&2; exit 2; fi
done
for vm in graal hotspot; do
    java="${GRAALVM_HOME:-$JAVA_HOME}/bin/java"
    if [[ $vm == hotspot ]]; then java="${HOTSPOT_HOME:-$HOME/.local/opt/jdk-25.0.5.1+2}/bin/java"; fi
    for spec in "${cases[@]}"; do
        read -r name count <<<"$spec"
        if (( $# )) && [[ " $* " != *" $name "* ]]; then continue; fi
        args=()
        heap=(-Xmx4g)
        dir=backend/_build/bench/$name
        if [[ $name == [A-Z]* ]]; then
            dir=backend/_build/awfy/ocaml
            heap=(-Xms2g -Xmx2g)
            args=("$name" 100 "$count")
        fi
        prefix="$out/$vm-$name"
        BENCH_ITERS="$count" BENCH_JSON_INPUT="$root/$dir/records.jsonl" \
            scripts/capped.sh "$java" "${heap[@]}" --enable-native-access=ALL-UNNAMED \
            --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED --sun-misc-unsafe-memory-access=allow \
            "-XX:StartFlightRecording=settings=profile,filename=$prefix.jfr" \
            -cp "$cp:$dir/jvm/classes" Main "${args[@]}" >"$prefix.log" 2>&1
        echo "$prefix.jfr"
    done
done
scripts/capped.sh java "$here/ProfileSummary.java" "$out"/*.jfr > "$out/profiles.csv"
