# Renaissance workloads: OCaml (ocamljc) against Java, Scala and Clojure

> [December 16 survey](../results/2026-12-16/renaissance.md). The results below preserve the earlier run and its configuration.

Workloads of the [Renaissance](https://renaissance.dev) benchmark suite (v0.16.2), each
written in OCaml, Java, Scala 3 and Clojure, and measured by Renaissance's own harness on
GraalVM, HotSpot and OpenJ9. The OCaml versions are compiled to JVM classes by ocamljc
(`backend/`) and packaged as a library jar with a Java facade (`ocamlj lib`), so all four
languages run in separate JVM processes under the same harness, flags and heap.

```
backend/bench/renaissance/run.sh            # build and run on GraalVM and HotSpot
backend/bench/renaissance/run.sh build      # Renaissance with the ocaml4j group added
backend/bench/renaissance/run.sh run hotspot openj9
CONFIG=test backend/bench/renaissance/run.sh run   # Renaissance's small "test" inputs
```

`build` fetches Renaissance at tag v0.16.2 (pinned to its commit) into
`~/.cache/ocaml4j/renaissance-0.16.2`, copies `benchmarks/ocaml4j` into it as a new sbt
subproject with the OCaml jar and ocaml4j's runtime jar in its `lib/`, adds it to
`build.sbt` (`ocaml4j.sbt.in`) and builds Renaissance's bundle (`sbt renaissancePackage`).
To keep the build small, only the projects of the original workloads are kept besides the new
one (`RENAISSANCE_ALL=1` builds them all). `run` runs each benchmark in its own JVM, as Renaissance
recommends, and writes its JSON and CSV to `results/<jvm>/`, and the tables to `results/summary.md`
(`summarize.py`). The JDKs default to the paths in
`run.sh` and can be set with `GRAALVM_HOME`, `HOTSPOT_HOME` and `OPENJ9_HOME`.

## The benchmarks

The group `ocaml4j` has one benchmark per workload and language, named
`<workload>-<language>`: `mnemonics-ocaml`, `fj-kmeans-clojure` and so on. Each has the
original's parameters, repetitions, `test` configuration and validation (the same expected
hash or centres), and the originals (`mnemonics`, `scala-kmeans`, ...) run alongside as a check.

| workload | what it does | OCaml | Java | Scala 3 | Clojure |
|---|---|---|---|---|---|
| mnemonics | every phrase of dictionary words a phone number spells (162,500), with sets and maps rebuilt on every step | `Set`, `Map` | the original's code (JDK streams) | immutable collections | persistent collections |
| par-mnemonics | the same, the top-level words in parallel | domains | the original's code (parallel streams) | futures | futures |
| scala-kmeans | k-means, 500,000 3-D points, 32 clusters, immutable points grouped by closest mean | records, arrays of lists | streams' `groupingBy` | the original's code | `group-by`, `deftype` |
| fj-kmeans | k-means, 500,000 5-D points, fork/join over ranges, 4 runs of 50 iterations | domainslib `async`/`await` | the original's code (`RecursiveTask`) | `RecursiveTask`, immutable `Vector`s | reducers' `fold` |

Each port keeps the original's algorithm and its inefficiencies (mnemonics rebuilds its
digit-string map at every step, as the original does), so that the languages do the same work.
The inputs are generated in set-up, outside the measured operation, the same for every
language (the original's `java.util.Random` seeds); results are converted to Java values only
for validation, which Renaissance runs after the measurement.

Not ported: `philosophers` and the other STM benchmarks (ScalaSTM has no counterpart in Java or
OCaml's standard library), `scala-doku` (a SAT solver library), `scrabble` (GPL), and the
benchmarks built on large frameworks (Spark, Neo4j, Finagle, Akka, Netty).

Fairness notes:

- All four languages run with the same JVM flags: `-Xms4g -Xmx4g` and the three that
  ocaml4j's runtime needs (`--enable-native-access=ALL-UNNAMED`,
  `--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED`, `--sun-misc-unsafe-memory-access=allow`).
- OCaml code compiled by ocamljc is plain JVM bytecode; it does not use Truffle. Its values are
  ocaml4j's representation (blocks, boxed floats outside float arrays and float records).
- fj-kmeans' fork/join pool has `thread_count` workers (the number of processors) in Java and
  Scala, `thread_count` domains in OCaml (domainslib); Clojure's reducers use the common
  fork/join pool, of the number of processors minus one, plus the calling thread.
- The mnemonics dictionary (36 words) and k-means' initial indices pass through the OCaml
  facade's conversion inside the measured operation; it is negligible next to the workloads.

## Results

> These results predate the compiler optimisation rounds of December 8–10, 2026, which made ocamljc's
> code 25–30% faster on AWFY. The OpenJ9 results are historical.

Measured 2026-12-08 on an AMD Ryzen 9 9955HX (26 logical CPUs available), 47 GB, Linux 6.8;
each benchmark in its own JVM with Renaissance's default repetitions, the summary taking the
second half as the steady state (`results/summary.md`; the raw times are in
`results/<jvm>/<benchmark>.csv`). The original Renaissance benchmark next to the Java port
is a check that the ports do the same work: on GraalVM and HotSpot they agree within 9%
(on OpenJ9, the original scala-kmeans takes 250 ms and the Java port 152).

#### graalvm: OpenJDK 64-Bit Server VM 25.0.2+10-jvmci-b01

median ms after warm-up (min); lower is better

| workload | OCaml (ocamljc) | Java | Scala 3 | Clojure | Renaissance's original |
|---|---:|---:|---:|---:|---:|
| fj-kmeans | 2678 (2654) | 1094 (1090) | 995 (991) | 2952 (2796) | 1098 (1087) |
| mnemonics | 837 (833) | 1612 (1601) | 1353 (1351) | 2472 (2466) | 1523 (1516) |
| par-mnemonics | 697 (693) | 1318 (1314) | 1129 (1123) | 2040 (2025) | 1205 (1193) |
| scala-kmeans | 209 (202) | 92 (91) | 93 (90) | 495 (491) | 92 (91) |

#### hotspot: OpenJDK 64-Bit Server VM 25.0.5.1+2-LTS

median ms after warm-up (min); lower is better

| workload | OCaml (ocamljc) | Java | Scala 3 | Clojure | Renaissance's original |
|---|---:|---:|---:|---:|---:|
| fj-kmeans | 1734 (1704) | 1117 (1112) | 611 (607) | 1995 (1982) | 1126 (1120) |
| mnemonics | 949 (937) | 1240 (1231) | 1233 (1227) | 2549 (2540) | 1316 (1304) |
| par-mnemonics | 777 (773) | 1050 (1040) | 1060 (1045) | 2093 (2081) | 1082 (1076) |
| scala-kmeans | 263 (259) | 84 (83) | 100 (94) | 510 (503) | 88 (86) |

#### openj9: Eclipse OpenJ9 VM 25.0.5.0.3+1-openj9-0.63.0

median ms after warm-up (min); lower is better

| workload | OCaml (ocamljc) | Java | Scala 3 | Clojure | Renaissance's original |
|---|---:|---:|---:|---:|---:|
| fj-kmeans | – | 881 (825) | 1540 (1534) | 2192 (2119) | 846 (840) |
| mnemonics | 1469 (1451) | 1266 (1257) | 1517 (1490) | 3278 (3272) | 1305 (1297) |
| par-mnemonics | 1232 (1219) | 1091 (1079) | 1243 (1231) | 2962 (2952) | 1017 (1008) |
| scala-kmeans | 219 (206) | 152 (151) | 367 (361) | 559 (550) | 250 (245) |

OCaml's time over Java's:

| workload | GraalVM | HotSpot | OpenJ9 |
|---|---:|---:|---:|
| mnemonics | 0.52× | 0.77× | 1.16× |
| par-mnemonics | 0.53× | 0.74× | 1.13× |
| scala-kmeans | 2.27× | 3.13× | 1.44× |
| fj-kmeans | 2.45× | 1.55× | – (OpenJ9 crash, below) |

- **mnemonics, par-mnemonics:** the OCaml port is the fastest of the four languages on GraalVM
  and HotSpot, 1.3–1.9× faster than Java and Scala, whose ports rebuild hash-based collections
  and stream pipelines at every step where OCaml's rebuilds balanced trees (`Set`, `Map`).
  On OpenJ9 it is 13–16% behind Java. Clojure's persistent collections take 1.5–2.7× Java's time.
- **scala-kmeans, fj-kmeans:** OCaml is 1.4–3.1× behind Java. These have not been profiled
  yet. Both are float loops over `float array` points, and the likely costs are floats boxed
  between the loops (the distance accumulates in a local `float ref`;
  unboxed ref cells cover integers only) and fj-kmeans' merging of groups by copying lists
  (`@`) where Java merges into a map. Scala is within 10% of Java on scala-kmeans except on
  OpenJ9 (2.4×), and on fj-kmeans faster than Java on GraalVM and HotSpot (0.91×, 0.55×) but
  slower on OpenJ9 (1.75×). Clojure is the slowest of the four on every JVM.
- **OpenJ9 crashed in fj-kmeans-ocaml** with a segmentation fault in its own garbage
  collector (`jitWalkContinuationStackFrames`, called from the scavenger's scan of
  `jdk.internal.vm.Continuation` objects; OpenJ9 0.63.0, JDK 25.0.5). ocaml4j runs OCaml
  domains and effects on continuations, and fj-kmeans-ocaml is the workload that creates the
  most of them (domainslib's tasks). The same benchmark ran to completion on OpenJ9 with
  Renaissance's `test` inputs, so the crash is intermittent or depends on the heap; it is an
  OpenJ9 defect (a JVM must not fault whatever the program does) and is not worked around here.

## Files

- `benchmarks/ocaml4j/`: the sbt subproject: one benchmark class per workload and language
  (Java), a base class per workload (parameters, inputs, validation), the Scala ports
  (`src/main/scala`), the Clojure ports (`src/main/resources/ocaml4j/*.clj`) and, from
  Renaissance unchanged but for the package, `MnemonicsCoderWithStream.java` and
  `JavaKMeans.java`.
- `ocaml/`: the OCaml ports (`src/`), an `ocamlj` library project whose jar has the Java facade
  `org.renaissance.ocaml4j.OCamlWorkloads` (`src/workloads.mli`).
- `LICENSE.MIT`, `LICENSE.APACHE2`: Renaissance's licenses for the code taken from it and the
  ports of it (mnemonics and scala-kmeans: MIT; fj-kmeans: Apache 2.0).
