# Are We Fast Yet?: OCaml (ocamljc) against Java, Scala and Clojure

> [December 16 survey](../results/2026-12-16/awfy.md). The results below preserve the earlier run and its configuration.

The 14 benchmarks of [Are We Fast Yet?](https://github.com/smarr/are-we-fast-yet) (AWFY;
Marr, Daloze and Mössenböck, DLS 2016) written in OCaml, Scala 3 and Clojure, next to
upstream's Java, and run on GraalVM and HotSpot. AWFY is built for comparing
languages: every port uses the same small collection library (`som`: `Vector`, `Set`,
`Dictionary`, the same `Random`) and the same algorithm, written in the target language's
idiom but without changing what work is done. The OCaml is compiled to JVM classes by ocamljc
(`backend/`), and also by ocamlopt as a native reference.

```
backend/bench/awfy/run.py --forks 3                        # all languages, GraalVM and HotSpot
backend/bench/awfy/run.py --jvms hotspot --only Richards,Json
backend/bench/awfy/run.py --quick --iterations 2           # check every port verifies
```

`run.py` fetches AWFY at a pinned commit into `~/.cache/ocaml4j/are-we-fast-yet` (or
`AWFY_DIR`), builds each language into `backend/_build/awfy` (javac `--release 21` on
upstream's Java sources; Scala 3's `dotc`; ocamljc via `jc.sh`; ocamlopt), and runs every
benchmark, language and JVM in its own process under `scripts/capped.sh`. Clojure runs from
source (Clojure's compiler loads the files at start-up, before the timed iterations). The JDKs
default to the paths in `run.py` and can be set with `GRAALVM_HOME` and `HOTSPOT_HOME`
(`--jvms openj9` with `OPENJ9_HOME` also works; OpenJ9 is not a target of this project).

Each process runs AWFY's harness (`Harness BENCHMARK ITERATIONS INNER-ITERATIONS`), ported to
each language with the same output; each iteration runs the benchmark's inner loop and
checks its result. The inner iterations are upstream's (`rebench.conf`), 100 iterations per
process as AWFY does for JIT-compiled VMs. The number reported is the median of the second
half of the iterations (after warm-up), and the summary is AWFY's: the geometric mean over the
benchmarks of each language's time relative to Java's on the same JVM.
`results/awfy.csv` has every iteration's time and `results/summary.md` the tables.

## The ports

All three follow upstream's Java class by class, keeping its algorithms, data structures and
quirks: `Vector.sort`'s swap that is not implemented, the Json parser that reads its input as
one-character strings, Havlak's `Vector.at` that returns null past the end, DeltaBlue's
planner over symbolic strengths in an identity dictionary.

- **OCaml** (`ocaml/`): records with mutable fields for objects; variants where Java uses null
  or subclasses (`No_task`, `No_constraint`, the red-black tree's `Nil`); closures for
  Richards' task functions; functors for the dictionary and red-black tree over their key's
  hash or order. `som.ml` is the collection library; `harness.ml` the harness.
- **Scala 3** (`scala/`): classes, traits and enums as in Java; `Som.scala` is the collection
  library (in package `awfy.som`, apart from Scala's own `Vector`, `Set` and `List`).
- **Clojure** (`clojure/awfy/`): `deftype`s behind `definterface`s, with primitive `long` and
  `double` fields and type hints throughout; every file sets `*warn-on-reflection*` and
  `*unchecked-math* :warn-on-boxed` and loads with neither warning. Mutable fields are
  `^:unsynchronized-mutable`. Clojure's own persistent collections are not used, as AWFY asks.

`gen_json_data.py` writes the Json benchmark's input (from upstream's `Json.java`) as a
source file for each port.

Fairness notes:

- Every JVM run has the same flags: `-Xms2g -Xmx2g` and the three that ocaml4j's runtime
  needs (`--enable-native-access=ALL-UNNAMED`,
  `--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED`, `--sun-misc-unsafe-memory-access=allow`).
- ocamljc's output is plain JVM bytecode (no Truffle); OCaml values use ocaml4j's
  representation, in which an `int` is a 63-bit tagged integer and a float outside a float
  array or float record is boxed.
- The harnesses time each iteration in microseconds, as upstream's: `System.nanoTime` in Java,
  Scala and Clojure; `Unix.gettimeofday` in OCaml (on the JVM, ocaml4j's is `Instant.now()`,
  of microsecond resolution on Linux), which is not monotonic but is enough for iterations of
  milliseconds.

## Results

Measured 2026-12-11 at commit 8562afb on an AMD Ryzen 9 9955HX (26 logical CPUs available), 47 GB,
Linux 6.8; three processes per benchmark, language and JVM, pinned to 8 CPUs, 100 iterations
each, the inner iterations of upstream's `rebench.conf`. Each number is the median over the
three processes. ocamlopt is OCaml 5.5.2 without flambda and with the default GC settings; its
column is the same in both tables. Bold is the fastest JVM language.

#### GraalVM CE 25.0.2

median ms per iteration after warm-up (the second half of the iterations); lower is better

| benchmark | OCaml (ocamljc) | Java | Scala 3 | Clojure | OCaml (ocamlopt) |
|---|---:|---:|---:|---:|---:|
| DeltaBlue | 12.14 | **4.69** | 4.80 | 11.21 | 12.30 |
| Richards | 51.84 | **37.96** | 40.96 | 55.15 | 63.19 |
| Json | 50.51 | **23.12** | 23.38 | 27.90 | 49.04 |
| CD | 27.62 | 19.34 | **16.41** | 26.32 | 40.30 |
| Havlak | 60.51 | 21.55 | **21.12** | 32.56 | 123.09 |
| Bounce | 11.81 | 8.14 | **7.01** | 11.16 | 25.34 |
| List | 24.43 | 9.19 | **9.11** | 15.72 | 20.10 |
| Mandelbrot | 26.84 | 26.87 | 26.86 | **26.58** | 26.13 |
| NBody | **9.93** | 10.10 | 10.11 | 10.34 | 9.87 |
| Permute | 15.48 | **10.83** | 10.83 | 14.60 | 17.12 |
| Queens | 16.62 | **5.59** | 5.60 | 12.61 | 14.82 |
| Sieve | 37.36 | 22.09 | **15.80** | 20.56 | 25.59 |
| Storage | 32.26 | 22.30 | 19.78 | **18.38** | 99.66 |
| Towers | 25.32 | 11.55 | **11.11** | 12.16 | 33.82 |
| **geometric mean, ÷ Java** | 1.76× | 1.00× | 0.95× | 1.32× | 2.15× |

#### HotSpot (Temurin 25.0.5.1)

median ms per iteration after warm-up (the second half of the iterations); lower is better

| benchmark | OCaml (ocamljc) | Java | Scala 3 | Clojure | OCaml (ocamlopt) |
|---|---:|---:|---:|---:|---:|
| DeltaBlue | 9.32 | **5.52** | 10.48 | 8.58 | 12.30 |
| Richards | 46.43 | **32.02** | 33.74 | 48.05 | 63.19 |
| Json | **34.09** | 37.85 | 39.09 | 47.41 | 49.04 |
| CD | 27.20 | 17.29 | **16.38** | 20.51 | 40.30 |
| Havlak | 61.75 | 20.53 | **20.17** | 28.85 | 123.09 |
| Bounce | 11.84 | **9.60** | 9.63 | 12.28 | 25.34 |
| List | 22.02 | 11.69 | **9.50** | 14.43 | 20.10 |
| Mandelbrot | **24.52** | 24.53 | 24.58 | 24.71 | 26.13 |
| NBody | 12.10 | 9.60 | 10.91 | **9.52** | 9.87 |
| Permute | 18.34 | **12.47** | 12.49 | 12.89 | 17.12 |
| Queens | 19.55 | 8.52 | **8.39** | 12.93 | 14.82 |
| Sieve | 32.94 | **14.42** | 19.44 | 18.57 | 25.59 |
| Storage | 40.06 | 19.87 | 18.94 | **18.57** | 99.66 |
| Towers | 25.39 | **9.49** | 10.17 | 13.04 | 33.82 |
| **geometric mean, ÷ Java** | 1.67× | 1.00× | 1.07× | 1.24× | 2.09× |

Summary, as geometric means over the 14 benchmarks:

| | GraalVM | HotSpot |
|---|---:|---:|
| OCaml (ocamljc) ÷ Java | 1.76× | 1.67× |
| Scala 3 ÷ Java | 0.95× | 1.07× |
| Clojure ÷ Java | 1.32× | 1.24× |
| OCaml (ocamljc) ÷ OCaml (ocamlopt) | 0.82× | 0.80× |
| OCaml (ocamljc) ÷ Scala 3 | 1.85× | 1.56× |

- **ocamljc's output takes 1.7–1.8× Java's time and is about 20% faster than native ocamlopt.**
  On 2026-12-08, before the optimisation rounds, it was 2.4× Java and 1.1× ocamlopt. It is
  faster than ocamlopt on DeltaBlue, Richards, CD, Havlak, Bounce, Storage and Towers on both
  JVMs: the allocation-heavy benchmarks, where the JVM's garbage collectors and escape analysis
  do better than OCaml's default minor heap (native Storage takes 100 ms by default, 70 ms with
  `OCAMLRUNPARAM=s=4M`). It is behind ocamlopt on List, Queens and Sieve.
- **Against Java it ranges from 0.9× to 3×.** Json on HotSpot is faster than Java, and
  Mandelbrot and NBody on GraalVM are level with it. The largest gaps are Havlak (2.8–3.0×),
  Queens (2.3–3.0×), List (1.9–2.7×) and Towers (2.2–2.7×). Generated code uses arrays behind a wrapper object, ints
  and floats boxed in generic code, `Some` and tuples where Java uses null, and exception
  checks after calls.
- **Scala 3 is level with Java** (0.95–1.07×): the ports are close to Java's classes and compile
  to much the same bytecode. **Clojure** with type hints and `deftype`s is 1.24–1.32× Java.
- **Run to run:** DeltaBlue is bimodal on both JVMs for ocamljc (two steady speeds, about 25%
  apart, from one process to the next); the other benchmarks vary by a few percent.

## Files

- `ocaml/`, `scala/`, `clojure/awfy/`: the ports, one file per benchmark (Scala's micro
  benchmarks share `Micro.scala`); `json_data` files are generated.
- `run.py`: the build, the runs and the summary; `gen_json_data.py`: the Json input.
- `LICENSE`, `LICENSE.APACHE2`: the licenses of the code the ports translate (MIT; Mario
  Wolczko's for Richards and DeltaBlue; revised BSD for NBody and Mandelbrot; Apache 2.0 for
  Havlak). Each port names its source and license in its header.
