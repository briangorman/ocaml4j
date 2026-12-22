# Havlak architecture experiments

[Results, interpretation and limitations](../results/2026-12-16/havlak-arch/README.md)

These are disposable research builds for commit b7b097e, outside the normal compiler and runtime. The OCaml fork uses diagnostic frames to test propagation. The independent Java layout experiments substitute hand-written, benchmark-specific operations in generated M_Havlak.java. Their layouts are incompatible with arbitrary OCaml code. The generated names and expected counts deliberately tie the rewrite to the measured revision.

## Reproduce

Use the repository root, Linux with CPUs 0–5 available, the OCaml 5.5.2 switch, both JDKs from the AWFY runner, and the populated compiler source and bytecode build under toolchain/target/build/ocaml-5.5.2. The existing Scala AWFY build and peers.cp are required. Build those with the Scala runner command below if missing. The script copies the OCaml tree into a fresh temporary workspace. Allow roughly 400 MB per build.

```bash
source env.sh
mvn -o -DskipTests package -pl core
backend/bench/awfy/run.py --only Havlak --langs scala --jvms graalvm --iterations 1 --results "$(mktemp -d)"
bash backend/bench/havlak_arch/build.sh
# Use the path printed after "Built probes in" as WORK.
python3 backend/bench/havlak_arch/measure.py "$WORK"
```

Use --check-only after the workspace argument for the five-size check. Timings go to CSV files in WORK. The measurement script runs the same Java commands as the investigation, with a small forwarding Main for Scala so the same allocation probe can run its harness. To inspect the Scala classes directly, run

```bash
javap -c -p -classpath backend/_build/awfy/scala awfy.som.Vector \
  'awfy.som.Dictionary$Entry' 'awfy.som.Dictionary$IdEntry' \
  awfy.havlak.UnionFindNode awfy.havlak.HavlakLoopFinder
```

## Files

- [fork.patch](fork.patch) instruments Translcore, Closure and the JVM backend. Only HAVLAK_READS=1 changes the inlined array primitives.
- [control.patch](control.patch) instruments a separate ocamljc with stock compiler-libs. Compare no-debug.facts with control-g.facts.
- [variants.py](variants.py) applies the generated Java replacements. [Kernels.java](Kernels.java) supplies their storage and operations. The control j recompiles the original generated Java with the same javac.
- [build.sh](build.sh) creates the isolated copies, checks generated call counts and builds the comparison classes. [measure.py](measure.py) checks benchmark outputs and records elapsed time, allocation and GC metrics.
