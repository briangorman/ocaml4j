# Performance survey · December 16, 2026

[Representation analysis](../../../MEMORY-LAYOUT.md) · [Build prerequisites](../../../README.md#build-run-and-test)

Runtime and compiler from `21907ab`. Linux x86-64, Ryzen 9 9955HX, 26 logical CPUs available, OCaml 5.5.2, GraalVM CE 25.0.2 and Temurin 25.0.5.1. The two target VMs ran the full AWFY, peer and Renaissance workload sets. OpenJ9 is an optional historical comparison and was excluded. The interpreter and native comparison runners used GraalVM for the JVM side.

**Scope.** This is a survey on a shared host. Several suites ran concurrently with different CPU affinities. AWFY used six logical CPUs, peers four, Renaissance eight and the interpreter four. The main compiled suite used the host affinity. Different heaps, fork counts, warm-up and CPU contention affect absolute times and parallel scaling. Compare columns within a run. Do not infer a regression from older tables. The Sieve representation comparison ran separately after these suites finished.

## Generated code

| Data | Protocol and result |
|---|---|
| [Compiled suite](compiled.txt) | 24 programs, 20 iterations, median last 10. Geometric mean of printed JVM/native ratios 1.006×. This includes three programs beyond the old 21-program M17 baseline. |
| [GraalVM peers](peers.md) · [HotSpot peers](stock.md) | 13 programs, 17 rows including worker counts and closure modes. One fork of 12 iterations, three fresh processes for JSON CLI. Java mapfunctor uses a mutable map, OCaml and Scala use persistent maps. |
| [AWFY](awfy.md) · [all iterations](awfy.csv) | 14 workloads, full inner sizes, 20 iterations, one fork per language and VM plus one native reference. Geometric mean relative to Java 1.71× and 1.79×. |
| [Renaissance](renaissance.md) · [all iterations](renaissance.csv) | 40 separate processes, four ports plus original, two VMs, default inputs and five repetitions. Median of final three. Shorter than the published default counts. |
| [Emitter comparison](em.json) · [repeat](repeat.json) | All 14 workloads, 20 iterations, then five selected workloads with three alternating forks of 40 iterations. C2 here means GraalVM with JVMCI compilation disabled. Direct/javac geometric mean 1.012× on Graal and 0.977× on C2 in the broad run. Graal Sieve ranged from 31 to 49 ms on direct in the repeat. Avoid attributing that spread to the emitter. |

Run from the repository root after building Maven, Dune and the compiled standard library. Use a fresh output directory to preserve the checked-in datasets.

```bash
source env.sh
out=$(mktemp -d)
python3 backend/bench/run.py --iters 20 > "$out/compiled.txt"
python3 backend/bench/peers.py --cold-runs 3 --md "$out/peers.md"
python3 backend/bench/peers.py --cold-runs 3 --tag stock --java "$HOME/.local/opt/jdk-25.0.5.1+2/bin/java" --md "$out/stock.md"
python3 backend/bench/awfy/run.py --iterations 20 --results "$out/awfy"
RESULTS_DIR="$out/renaissance" REPETITIONS=5 backend/bench/renaissance/run.sh all
scripts/capped.sh python3 backend/bench/emitters.py --iterations 20 --c2 --output "$out/em.json"
scripts/capped.sh python3 backend/bench/emitters.py --iterations 40 --c2 --forks 3 --only Havlak Queens Sieve List Towers --output "$out/repeat.json"
```

## Compiler

[Cold invocations](compile.csv) measured wall time from process launch to exit, three fresh output directories per case. The input was either `som.ml` or all 18 units in [AWFY order](../../awfy/run.py). Native ocamljc and the stage 2 JVM compiler used the same stage 1 library, disabled implicit library search and emitted classes without a launcher. Native ocamlopt used `-I +unix -c`. The output formats and link steps differ.

| Median wall ms | Native ocamljc | Self-hosted ocamljc | ocamlopt |
|---|---:|---:|---:|
| som.ml | 39 | 2,164 | 39 |
| All units | 263 | 4,403 | 280 |

For the separate [emitter run](em.json), native direct emission including Main took 283 ms median. Java output took 197 ms plus 1,972 ms fresh javac or 343 ms warm javac (median of final four). The direct build wrote 424 classes, 1,622 methods and 620,581 bytes.

[Source phases](src.csv) and [typed-tree phases](cmt.csv) use [a disposable instrumented compiler](../../phases.py). Columns are CPU milliseconds. Each process compiles all units. The output directory is reused across seven runs. Source includes Main, typed trees exclude Main and the cost of creating the input artifacts. The driver interval includes startup, input processing and bookkeeping between units. Lambda includes typed-tree scans, translation and simplification. Lowering includes analysis and text generation. Parse, class generation and writing are separate. CPU time excludes blocked I/O. Separate column medians need not sum to the total.

| Median CPU ms | Driver/front end | Lambda | Closure | Load path | Lowering | Parse | Class generation | Write | Root collection | Total |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Source | 128 | 20 | 7 | 2 | 55 | 30 | 36 | 27 | <1 | 306 |
| Typed trees | 81 | 30 | 6 | 6 | 75 | 29 | 29 | 26 | 6 | 288 |

[Incremental builds](incremental.csv) time the four-unit fixture inside `Compiled.compile`, excluding Dune and launch. Five runs gave medians of 396 ms empty, 147 ms no-op, 209 ms dependency edit, 357 ms clean reference, 200 ms add module and 205 ms leaf edit. [Project phase traces](project.csv) came from three additional runs using temporary `System.nanoTime` marks around the named sections of [Compiled.java](../../../../tool/src/main/java/org/ocaml4j/tool/Compiled.java). Cache setup includes key calculation and directory creation. The final column is the original enclosing timer.

Self-hosting reached the stage 3 compiler. Elapsed seconds at stage boundaries were 0 (bytecode compiler), 22 (native standard library starts), 36 (native compiler-libs build), 60 (JVM standard library starts), 369 (JVM compiler-libs build) and 430 (done). No fixpoint comparison was included.

```bash
scripts/capped.sh python3 backend/bench/phases.py > "$out/src.csv"
scripts/capped.sh python3 backend/bench/phases.py --cmt > "$out/cmt.csv"
OCAMLJ_BENCH_INCREMENTAL=1 scripts/capped.sh backend/incremental-test.sh
OCAMLJC_STAGE1=native backend/selfhost.sh "$out/self"
```

## Profiles and object sizes

[Flight Recorder summary](profiles.csv) contains 42 recordings, one per VM for 14 AWFY workloads, six compiled programs and Renaissance scala-kmeans. The summary keeps up to eight main-thread leaf methods, allocated classes and allocation sites in the latter half by recording time. Percentages use all eligible samples in that category, including rows outside the top eight. Allocation weights estimate bytes. Leaf methods can reflect JIT inlining and sampling bias. In particular, a sample in an array helper or poll does not measure the marginal cost of removing that check. Linux perf counters were unavailable. Raw JFR files are omitted.

[profile.sh](../../profile.sh) records the first 20 workloads per VM after the compiled and AWFY suites are built. For the additional pair run the Renaissance jar with the runner's flags, `-XX:StartFlightRecording=settings=profile,filename=FILE.jfr` before `-jar` and `-r 20 scala-kmeans-ocaml` after the jar. Summarize with [ProfileSummary.java](../../ProfileSummary.java).

[Default sizes](layout.csv) matched on both VMs at 2 GiB max heap. [Compact sizes](compact.csv) used GraalVM with compact headers. The probe sums only the listed objects. [Header experiments](headers.csv) alternate compact headers off/on for three forks, 40 iterations each on GraalVM. The last 20 determine the median. Polylist dropped from 215 to 155 MB allocated per iteration and from 25.1 to 20.4 ms. List rose from 29.8 to 36.6 ms. Storage and Sieve allocated essentially the same amount. Keep compact headers experimental.

[Sieve samples](sieve.csv) use [sieve_layout.py](../../sieve_layout.py) to compile three versions of the same generated Java with javac. Each version runs once in each position. All forks check the benchmark result. Raw arrays are valid for this closed workload only. The JVM allocation counter includes startup after probe initialization, all iterations and shutdown up to the hook. Divide process bytes by 40 for the reported estimates. The emitter comparison uses the same convention with its own iteration count.

```bash
backend/bench/profile.sh "$out/jfr"             # or append e.g. Queens polylist
scripts/capped.sh python3 backend/bench/sieve_layout.py > "$out/sieve.csv"
cp=$(backend/corecp.sh)
mkdir -p "$out/probe"
javac -cp "$cp" -d "$out/probe" backend/bench/LayoutProbe.java
echo 'Premain-Class: LayoutProbe' > "$out/manifest"
jar cfm "$out/layout.jar" "$out/manifest" -C "$out/probe" .
scripts/capped.sh java -Xmx2g -javaagent:"$out/layout.jar" -cp "$out/layout.jar:$cp" LayoutProbe
# Repeat with -XX:+UseCompactObjectHeaders or with the other JDK.
```

## Interpreter and startup

[Interpreter suite](interpreter.txt) · [Microbenchmarks and effects](effects.txt) · [Compiled jar](compiled-cds.txt) · [Interpreter jar](interpreter-cds.txt)

The interpreter suite checks outputs and takes the final six of 12 samples. The typecore test times the bytecode OCaml compiler under three launch configurations, independently of ocamljc. Effects at depth 32 took 69.71 μs on continuations and 25.47 μs on unwind. The hello-world jar benchmark checks that the manifest entry class loads from AppCDS. Median startup fell from 240 to 182 ms for compiled code and 600 to 384 ms for the interpreter. These are separate five-process samples.

```bash
python3 tests/bench/suite/run.py --compiler
python3 tests/bench/run.py --effects
# Follow tests/bench/README.md to build each hello-world jar.
python3 tests/bench/run.py --uberjar PATH_TO_JAR
```
