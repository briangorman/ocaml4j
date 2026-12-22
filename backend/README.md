# ocamljc: OCaml compiled to JVM classes

1. OCaml's compiler-libs type-checks the source and translates it to Lambda. Simplif simplifies
   the Lambda code, then Closure performs closure conversion and inlining to produce Clambda.
2. `ocamljc` emits one Java class per compilation unit. Functions become static
   methods, integer and float expressions can stay unboxed, and static catch and exit become
   labelled blocks and breaks. [Compiler source](ocamljc.ml)
3. The code generator writes a small subset of Java, and [`jvm_java.ml`](jvm_java.ml) compiles
   that text to class files in the same process. `javac` is not used.
   The JVM runs the classes with the compiled OCaml standard
   library and the [core runtime](../core/src/main/java/org/ocaml4j/core/compiled/).

## Build, run and test

The cached standard-library build and the benchmark runners use Python 3.

```sh
source env.sh
scripts/capped.sh -m 6G -t 600 mvn -o -DskipTests package -pl core
(cd backend && ../scripts/capped.sh -m 6G -t 900 dune build)
backend/jstd.sh                                      # build or reuse stdlib, unix, str, threads
backend/jc.sh "$(backend/jstd.sh)" out prog.ml       # a program (units in link order); -g for
                                                     # backtraces (or OCAMLJC_FLAGS=-g)
scripts/capped.sh -m 4G -t 300 java --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED \
  -cp "$(backend/corecp.sh):$(backend/jstd.sh)/classes:out/classes" Main [args]
backend/bench/run.py [--only fib,nbody]               # against ocamlopt and Java versions
backend/bench/peers.py --iters 30                    # compare with Scala 3, Java and Clojure
backend/bench/renaissance/run.sh                     # Renaissance workloads, 4 languages, 2 target JVMs
backend/bench/awfy/run.py                            # Are We Fast Yet?, 4 languages, 2 target JVMs
backend/difftest.sh [pattern]                        # tests/ocaml against ocamlopt
scripts/capped.sh -m 24G -t 3600 mvn -o verify -Ptestsuite-jvm -pl tests -Dtest=OCamlTestsuiteTest
```

- `--add-exports java.base/jdk.internal.vm=ALL-UNNAMED` is needed by effects (fibers are
  `jdk.internal.vm.Continuation`s).
- `-Docamljc.argv0=PATH` sets `Sys.argv.(0)` (a launcher script's path); the default is `main`.
- Sources are compiled from their directory with relative names, as with ocamlopt, so that
  backtraces show the same file names.

After `ocamlj toolchain bootstrap` and a core build, run `backend/selfhost.sh` to build
`ocamljc` on the JVM. Add `--fixpoint` to rebuild with the resulting compiler and check that
the output matches.

The benchmark runners build the default standard library with the selected `OCAMLJC`.
The cache accounts for the compiler, flags and library sources. `jstd.sh` prints the
specific library generation it built or reused. Keep that path for the entire compile
and run. Generations are retained under `jstd.generations` so another build can update
the `jstd` symlink while a program is using an older generation.
For comparisons with a prebuilt library, pass its directory explicitly to `--std`.
The runners stop on an output
mismatch against native OCaml or an incomplete timing run.

The compiled standard library uses the upstream OCaml sources, with a local
[`Scanf` patch](scanf.patch) for direct string input and smaller initial token buffers.
The patch applies to a build copy and participates in the standard-library cache key.

Run programs under `scripts/capped.sh`, as everything else in the repository; the scripts here do.

### Peer benchmark runs

```sh
backend/bench/peers.py --only knucleotide,boyer,parallelwordcount,higherorder,jsoncli \
  --iters 12 --forks 3 --cold-runs 5 --md /tmp/peers-graal.md
# Add --java /path/to/temurin/bin/java to repeat on HotSpot C2.
```

The peer runner reports the median of each process's final half of iterations. With
`--forks`, it reports the median and range of those per-process values. Use `--tag` to
give concurrent runs separate build directories. `parallelwordcount` reports 1, 2,
and 4 workers on the same pre-tokenized corpus. Each iteration includes creating workers
and merging their local maps.
`higherorder` reports known, runtime-selected, and escaping closure calls separately.

`jsoncli` uses one generated 12,000-record JSON Lines fixture and a fixed three-field
schema. The OCaml versions use `Scanf`, while the other versions use JVM regular expressions
for that schema. Its steady-state measurements cover parsing, filtering, and aggregation
after reading the fixture. On Linux and macOS, `--cold-runs` also reports fresh-process wall
time through exit and median peak RSS. That separate measurement includes startup and
reading the file.

## Design and measurements

- [Memory layout analysis](MEMORY-LAYOUT.md)
- [Benchmark results and profiling commands](bench/results/2026-12-16/README.md)
- [Self-hosting the JVM compiler](selfhost.sh)
- Results against Scala 3, Java, Clojure and native OCaml. [Peer benchmarks](bench/PEERS.md)
- Renaissance workloads in OCaml, Java, Scala 3 and Clojure under Renaissance's harness, on
  GraalVM, HotSpot and OpenJ9. [Renaissance comparison](bench/renaissance/README.md)
- The 14 Are We Fast Yet? benchmarks in OCaml, Java, Scala 3 and Clojure, on GraalVM, HotSpot
  and OpenJ9, with ocamlopt for reference. [AWFY comparison](bench/awfy/README.md)

## Emitters

`-jvm-emitter` selects how classes are written. `OCAMLJ_EMITTER` sets the same choice for
`bin/ocamljc`, `jc.sh`, `jstd.sh` and `selfhost.sh`; the flag takes precedence. The project tool
(`ocamlj build`, `run`, `jar`) always uses `direct` (since 2026-12-21).

| Emitter | Output |
|---|---|
| `direct` (default) | Class files for every program, from the generated Java text |
| `java` | The same text as `.java` files, for javac. The reference for `direct`, and the way to read the generated code |

To inspect the generated code and check the direct emitter against javac:

```sh
source env.sh
bin/ocamljc example.ml -o out
bin/ocamljc -jvm-emitter java example.ml -o out-java     # leaves out-java/M_Example.java
backend/classdiff.py out/classes out-java/classes --show 5
java -cp "$(backend/corecp.sh)" backend/VerifyClasses.java out/classes "$(backend/jstd.sh)/classes"
backend/emitter-test.sh
```

`classdiff.py` fails on a missing or extra member, different flags or exception tables, or a call
on a different line (backtraces depend on them). It only counts differences in instructions: a few
methods jump differently.

New generated code must stay within the Java that `jvm_java.ml` reads, or the compiler stops with
an error naming the class and line. A JDK class that the text mentions must be in the `JDK` list of
core's `PrimitiveTable`. Run `emitter-test.sh` after changing either side.

### Measuring emitters

See the [direct emission and javac measurements](bench/migration/direct.json). The [earlier measurements](bench/migration/README.md)
are of emitters that have since been removed.

Run `python3 backend/bench/emitters.py --c2 --iterations 30 --forks 3` with
JDK 25 and the built compiler. Use `--only Sieve Mandelbrot` for a shorter run.
The runner writes raw samples to `backend/_build/emitters.json` or `--output`.
Select emitters with `--modes` (default: `java direct`). Run without competing builds.
The C2 option disables the JVMCI compiler on the same GraalVM installation. It does not select
a different JDK.

- Each mode builds all 18 AWFY units. The runner records five ocamljc runs,
  one fresh javac process, eight in-process javac compilations (use the last
  four for warm timing), Java and class bytes, class counts and method counts.
  `java_sources` counts files sent to javac.
- Each workload runs in a fresh VM and verifies its own answers. Compare
  medians of the second half per fork. Allocated bytes cover all threads
  from probe initialization through shutdown, including warm-up. Collection
  time is the VM's cumulative GC time in milliseconds.
- `OCAMLJ_BENCH_INCREMENTAL=1 backend/incremental-test.sh` times the project
  compiler on an empty cache, no-op rebuild, dependency edit, clean reference,
  module addition and leaf edit. Each uses a fresh tool JVM, with OCaml typing and program execution outside the timer.
- `OCAMLJ_EMITTER=java backend/difftest.sh` runs the differential tests through javac.
