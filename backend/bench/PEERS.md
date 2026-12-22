# ocaml4j compared with Java, Scala 3 and Clojure

The original eight programs below are written in OCaml, Java, Scala 3 and Clojure.
The JVM implementations use the same JVM build for each comparison.
OCaml is compiled to JVM classes by `ocamljc`. The other columns give each language's usual
fast style. Native `ocamlopt` is shown for reference.

The runner now also includes `knucleotide`, `boyer`, parallel word count at three
worker counts, three higher-order call modes, and a JSON CLI with fresh-process
measurements. [Run the expanded suite](../README.md#peer-benchmark-runs).

> These results predate the move to OCaml 5.5.2 and the compiler optimisation rounds of December 8–10, 2026. See the December 16 peer runs on
> [GraalVM](results/2026-12-16/peers.md) and [HotSpot](results/2026-12-16/stock.md).

## Expanded suite snapshot

The full run after the string comparison, hashing, and scanner changes used three processes
per case with 12 iterations each and the median of the last six iterations per process.
Every program matched native OCaml's output. These are geometric means of ocaml4j time
divided by peer time over all 17 steady-state cases, counting each variant once.

| JVM | Native OCaml 5.2.1 | Java | Scala 3.10.1 | Clojure 1.12.8 |
|---|---:|---:|---:|---:|
| GraalVM CE 25.0.2 | 1.00× | 1.52× | 1.52× | 1.03× |
| Temurin 25.0.5.1, HotSpot C2 | 1.09× | 1.83× | 1.61× | 1.17× |

On the original eight workloads in the same run, ocaml4j was within 1% of Scala on both JVMs.
Four-worker word count took 4.7 ms versus Scala's 1.2 ms on GraalVM, and 7.1 ms versus 1.0 ms on
HotSpot. Across five fresh JSON CLI launches per language, ocaml4j took 347 ms on GraalVM and
331 ms on HotSpot. Scala took 195 ms and 174 ms respectively, and native OCaml took about 6–7 ms.
Startup measurements are separate from the steady-state ratios.

## Original comparison

The historical tables below use two JDK builds:

- **GraalVM CE 25.0.2:** the Graal JIT compiler, which ocaml4j develops on.
- **Temurin 25.0.5:** a stock OpenJDK with HotSpot's C2 JIT compiler, the default JVM of most
  installations.

Times are in milliseconds. Each figure is the steady state: the median of the last 6 of
12 runs in one process. Lower is better, and **bold** marks the fastest JVM language on that JDK.

## GraalVM (Graal JIT)

| program | what it exercises | OCaml (ocamljc) | Java | Scala 3 | Clojure | ocamlopt (native) |
|---|---|---:|---:|---:|---:|---:|
| fib | recursive calls | **1.6** | 2.7 | 2.5 | 2.3 | 2.4 |
| binarytrees | allocation and GC of small trees | **38.1** | 55.4 | 42.0 | 78.1 | 53.2 |
| nbody | float arithmetic on mutable records | 10.2 | **8.3** | **8.3** | 8.9 | 7.7 |
| spectralnorm | float arrays, small function calls | 7.5 | **5.4** | 5.5 | 8.5 | 15.7 |
| fannkuch | small int arrays, permutations | 209.6 | 163.6 | **160.9** | 165.6 | 201.4 |
| mapfunctor | balanced-tree map, 200k int keys | 111.7 | 27.2 † | 129.2 | 152.5 | 70.9 |
| hashtbl | hash table, 200k int keys | 54.0 | **27.5** | 32.7 | 80.6 | 49.3 |
| polylist | map, filter, fold over a list | 23.3 | **16.9** | 20.1 | 52.9 | 13.0 |

## Stock OpenJDK (HotSpot C2 JIT)

| program | OCaml (ocamljc) | Java | Scala 3 | Clojure | ocamlopt (native) |
|---|---:|---:|---:|---:|---:|
| fib | **1.6** | **1.6** | 1.7 | 1.9 | 2.6 |
| binarytrees | 35.4 | **33.0** | 40.0 | 75.3 | 53.3 |
| nbody | 11.6 | **7.6** | 10.8 | 9.9 | 7.7 |
| spectralnorm | 8.2 | **5.4** | 5.5 | 7.3 | 15.7 |
| fannkuch | 220.5 | **164.9** | 170.2 | 185.0 | 201.8 |
| mapfunctor | 109.2 | 28.4 † | 128.7 | 157.4 | 70.2 |
| hashtbl | 74.9 | **19.6** | 42.1 | 77.4 | 49.8 |
| polylist | 26.6 | **21.2** | 23.9 | 38.0 | 13.5 |

† Java's version uses the mutable `java.util.TreeMap`. OCaml (`Map`), Scala (`immutable.TreeMap`)
and Clojure (`sorted-map`) use persistent maps, where an update returns a new map and leaves
the old one intact. Of the three persistent maps, OCaml's is the fastest on both JDKs.

## Integer code generation follow-up

Matched runs compared baseline commit `750327e` with the updated compiler on the same
benchmark sources and machine. Each OCaml build used its own runtime and rebuilt standard
library. For each workload and JDK, the table averages two process medians for each variant,
with each median taken over the last 15 of 30 iterations. Every process used the same
CPU affinity and each JVM used a 4 GiB maximum heap. All outputs matched native OCaml.

| program | GraalVM before | GraalVM after | GraalVM Scala 3 | C2 before | C2 after | C2 Scala 3 |
|---|---:|---:|---:|---:|---:|---:|
| fib | 1.64 | 1.68 | 2.48 | 1.63 | 1.62 | 1.63 |
| binarytrees | 34.74 | 35.95 | 40.03 | 33.09 | 33.79 | 35.94 |
| nbody | 9.93 | 9.25 | 8.31 | 11.42 | 10.44 | 10.78 |
| spectralnorm | 7.23 | 5.63 | 5.43 | 8.13 | 5.51 | 5.51 |
| fannkuch | 205.22 | 172.24 | 162.08 | 220.01 | 205.14 | 168.03 |
| mapfunctor | 109.26 | 109.04 | 136.72 | 113.32 | 113.39 | 137.40 |
| hashtbl | 50.49 | 49.00 | 25.21 | 67.45 | 65.43 | 37.18 |
| polylist | 21.25 | 21.43 | 18.98 | 25.01 | 24.93 | 22.82 |

Times are in milliseconds. Across all eight programs, the geometric mean of the
OCaml-to-Scala time ratios fell from 1.096× to 1.033× on GraalVM CE 25.0.2 and from
1.151× to 1.073× on Temurin 25.0.5.1 (C2). Hashtbl has the largest remaining gap on both
JDKs.

## Geometric means

The original 12-iteration results are relative to Java on the same JDK. Lower is better.

| | OCaml (ocamljc) | Java | Scala 3 | Clojure | ocamlopt |
|---|---:|---:|---:|---:|---:|
| Graal, all eight | 1.33 | 1.00 | 1.21 | 1.79 | 1.34 |
| Graal, without mapfunctor † | 1.13 | 1.00 | 1.00 | 1.52 | 1.21 |
| C2, all eight | 1.67 | 1.00 | 1.46 | 1.95 | 1.57 |
| C2, without mapfunctor † | 1.49 | 1.00 | 1.25 | 1.68 | 1.48 |

Each language's time on C2 relative to its time on Graal:

| | OCaml | Java | Scala 3 | Clojure |
|---|---:|---:|---:|---:|
| C2 ÷ Graal | 1.08 | 0.86 | 1.04 | 0.94 |

## Reading the results

- **Calls and allocation** (fib, binarytrees):
  - On Graal, OCaml is the fastest of the four.
  - On C2 it is level with Java on fib and within 7% on binarytrees; Java gains the most
    from C2 on these two programs.
  - On both JDKs OCaml beats native ocamlopt here.
- **Numeric loops** (nbody, spectralnorm, fannkuch): OCaml runs 1.2–1.4× Java on Graal and
  1.3–1.5× on C2. What remains is OCaml's 63-bit ints (a wrap per chain of arithmetic) and float
  records, which are objects holding a `double[]` (one more load per field than a Java class).
  Against type-hinted Clojure, OCaml is ahead on spectralnorm on Graal and behind elsewhere.
- **Collections:**
  - **Persistent maps:** OCaml's `Map` beats Scala's and Clojure's on both JDKs.
  - **Hash table:** `Hashtbl` matches native OCaml's speed. Its gap to Java and Scala is the
    standard library's design, not the compiler (see below). On Graal it is well ahead of
    Clojure's map; on C2 it is about level with Clojure.
  - **Lists:** lists of ints are boxed on the JVM, as in Java's and Scala's generic lists.
- **Graal against C2:**
  - ocamlj's generated code relies on Graal's escape analysis and inlining more than Java
    does, so OCaml is 8% slower on C2 overall, while Java is 14% faster there.
  - GraalVM is the recommended JDK for ocamlj programs, though every program also runs on a
    stock JDK.
- **Overall:** leaving out the mutable-map case, OCaml is 1.13× Java on Graal (Scala: 1.00)
  and 1.49× on C2 (Scala: 1.25), ahead of Clojure on both. Across the 21 programs of
  `backend/bench/run.py`, ocamljc runs at 1.02× native ocamlopt. It runs on the same JVM,
  with the same garbage collectors, profilers and libraries, as the rest of the Java ecosystem.

## What the comparison changed

Profiling OCaml against the other languages' versions led to these compiler and runtime
changes. Before them, OCaml was 1.24× Java on Graal and 1.53× on C2, without mapfunctor.

- **Polymorphic comparison of two ints** no longer allocates a work stack, which only Graal's
  escape analysis removed. With C2 that was most of `Hashtbl.find`: hashtbl went from 130–145 ms
  to 65–80 ms.
- **63-bit wrapping:** a chain of `+`, `-` and `*` wraps once, since the low 63 bits are the
  same however often it wraps. Division by a nonzero constant skips the zero check and, unless
  the divisor is −1, the wrap. Wrapping was the whole of spectralnorm's gap: 9.0 → 7.5 ms on
  Graal; with no wraps at all it ran at Java's 5.4.
- **Boxed int literals** outside `Long`'s cache (−128..127) are static constants. The
  placeholder that `List.map` and `filter` put in a new cell's tail allocated a `Long` per cell:
  polylist 27.5 → 23.3 ms.
- **Measured, no gain on Graal:**
  - float-returning functions return an unboxed `double`;
  - float primitives such as `sqrt` are direct `Math` calls.
  Graal already removed those boxes; the changes are kept because they cost nothing.

What the compiler can't change:

- **hashtbl:** OCaml's `Hashtbl` grows at two entries per bucket and scatters keys with its
  hash. Lookups cost 26 ns in both native OCaml and ocamljc. Java's `HashMap` given the same
  load factor and a scattering hash takes about 23 ns.

## How the comparison is made

- **Programs.** The OCaml programs are `tests/bench/suite/programs/*.ml` and
  `backend/bench/programs/*.ml`, unchanged. The ports are in `backend/bench/java`,
  `backend/bench/scala` and `backend/bench/clojure`. Each runs the same work and prints the
  same output, which the runner checks against ocamlopt's.
- **Style.** Each port is written the way a performance-minded programmer in that language
  would write it:
  - **Java:** records, classes with mutable fields, and the standard collections, using
    boxed `Long` keys as generic code does.
  - **Scala:** case classes, `List`, `immutable.TreeMap` and `mutable.HashMap`, with `while`
    loops in the numeric kernels.
  - **Clojure:** type hints and primitive `long`/`double` math in the numeric kernels; every
    port compiles without reflection or boxed-math warnings. It uses persistent maps (built
    with transients for the hash table) and `mapv`/`filterv`.
  - **OCaml:** the plain standard library, with no annotations.
- **Platform.**
  - Every JVM language uses `-Xmx4g` and the default GC (G1).
  - Programs are compiled once, on GraalVM, and the same class files run on both JDKs.
  - Scala 3.10.1, Clojure 1.12.8, OCaml 5.2.1.
  - AMD Ryzen 9 9955HX, Linux.
- **Noise.** Repeated runs agree within about 10% per program, and within 15–20% for the
  hash-table runs, which vary the most.
- **Startup.** Steady state is what long-running services and batch jobs see. Startup and
  warm-up are not part of these figures; the runner's first iterations show warm-up.

Reproduce with:

```sh
source env.sh
python3 backend/bench/peers.py --md /tmp/graal.md                          # GraalVM on PATH
python3 backend/bench/peers.py --java /path/to/openjdk/bin/java --md /tmp/c2.md   # stock HotSpot
```

`--only fib,nbody` and `--iters N` narrow a run. The Scala 3 compiler and Clojure are resolved
from Maven Central with `backend/bench/peers-pom.xml`. `backend/bench/run.py` compares ocamljc
against ocamlopt on all 21 programs of the suite.
