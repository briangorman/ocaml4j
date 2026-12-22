# Interpreter performance

> [December 16 results](../../backend/bench/results/2026-12-16/README.md#interpreter-and-startup).

The standard benchmark programs (ocaml4j against ocamlrun and ocamlopt, and the compiler
compiling itself) are in [suite/](suite/README.md), with measurements for each workload.

From the repository root, source `env.sh`, build with `mvn -DskipTests package`, and run
`python3 tests/bench/run.py --effects`. The runner compiles one fixed OCaml workload
for each reference runtime and checks results across runtimes before reporting times.
Warm measurements use the median of the last five of twelve samples in one process.
Cold timings include a fresh process and the same resource-cap wrapper for each runtime.
Each cold fib process runs eight calls to `fib 32`.

For the executable-jar check, use `bin/ocamlj new m8hello` and replace
`m8hello/src/main.ml` with `let () = print_endline "Hello, world!"`. Run
`bin/ocamlj uberjar` from inside that project and pass the generated jar to
`run.py --uberjar PATH`. The runner creates an AppCDS archive, verifies that
the manifest main class loads from it (`Main` for compiled jars or `JarMain` for interpreter jars), then measures both launch configurations.

## Measurements

GraalVM CE 25.0.2+10.1, OCaml 5.2.1, Linux x86-64, AMD Ryzen 9 9955HX.
Results are wall-clock times from a shared development machine. Use the
harness on a quiet machine for before-and-after comparisons.

| Warm workload | ocamlopt (ms) | ocamlrun (ms) | ocamlj (ms) | JVM/native | JVM/bytecode |
|---|---:|---:|---:|---:|---:|
| fib 32 | 9.124 | 45.112 | 37.610 | 4.12× | 0.83× |
| counting loop | 1.056 | 14.313 | 2.881 | 2.73× | 0.20× |
| mutual tail recursion | 0.374 | 1.925 | 9.289 | 24.82× | 4.82× |
| list map/fold | 1.497 | 3.088 | 9.591 | 6.41× | 3.11× |
| hash table with string keys | 3.394 | 5.253 | 20.412 | 6.01× | 3.89× |

The counting loop entered a compiled Truffle OSR target. To see this, set
`OCAMLJ_JAVA_OPTS=-Dpolyglot.engine.TraceCompilation=true` and look for
`opt done` on a target named `<OSR@…>`.

| Fresh process | ocamlrun | ocamlj | ocamlj with AppCDS |
|---|---:|---:|---:|
| hello bytecode | 14 ms | 537 ms | |
| fib bytecode | 317 ms | 1,742 ms | |
| hello uberjar | | 584 ms | 368 ms |

| Effects operation (µs) | ocamlopt | ocamlrun | Continuation | Unwind |
|---|---:|---:|---:|---:|
| handler setup and return | 0.03 | 0.06 | 1.28 | 8.95 |
| perform/continue, depth 0 | 0.02 | 0.09 | 6.82 | 5.98 |
| perform/continue, depth 8 | 0.04 | 0.14 | 12.93 | 9.32 |
| perform/continue, depth 32 | 0.05 | 0.31 | 92.74 | 474.58 |

Typed Java calls were profiled with
`OCAMLJ_TOOL_JAVA_OPTS=-Docamlj.profileInterop=true examples/run.sh --services`.
A direct bytecode or jar launch accepts `-Docamlj.profileInterop=true` as a JVM
option. These averages cover successful calls and include first-use binding resolution. Time inside the
method handle includes Java work and any callbacks the method invokes. The
binding column measures resolution and conversion outside that interval.

| Flagship test | Typed calls | Binding (µs/call) | Java invocation (µs/call) |
|---|---:|---:|---:|
| JDBC/H2 | 108 | 459 | 3,194 |
| JDBC/PostgreSQL | 108 | 886 | 3,316 |
| Netty | 846 | 104 | 6,356 |
| Kafka | 2,284 | 30 | 2,402 |

## Findings

- **Peak.** The counting loop met both targets. Fib beat bytecode and missed the native target. The remaining workloads missed both.
- **Tail calls (tried 2026-12-02, not kept).** Bounded direct tail calls (an `APPTERM` site calls its
  target directly until a per-thread chain of 128, then returns a `TailCall` that unwinds the chain)
  were prototyped with backtrace, fiber and stack-depth handling and passed the differential tests.
  A/B in one session (`-Docamlj.tailChain=0` vs `128`): mutual recursion 6.9 ms vs 8.3 ms, list and
  table unchanged within noise. The real calls cost more than the trampoline's allocation, because
  Graal does not inline mutually recursive targets into each other.
- **Allocation counters (fixed 2026-12-02).** `GuestAllocations.record`, in every value constructor,
  did a `ThreadLocal` lookup that Graal inlined into every compiled allocation site: compiled
  functions were up to 50 times larger and one failed to install under `-Pcompile-immediately`.
  After the fix: list 8.6 ms, table 16.1 ms (from 9.6 and 20.4 above).
- **Launcher class-data sharing (2026-12-02).** `bin/ocamlj` now keeps a dynamic CDS archive per
  class path (`~/.cache/ocaml4j/cds`, `-XX:+AutoCreateSharedArchive`; `OCAMLJ_CDS=0` turns it
  off; skipped when the class path has directories, which the JDK cannot archive). Hello bytecode:
  0.45 s before, 0.28-0.30 s from the second run (the first run writes the archive, 0.70 s). Test
  harnesses turn it off so that parallel JVMs do not race to write one archive.
- **Startup.** The hello uberjar met the one-second JIT target in this run. AppCDS is specific
  to the JDK and artifact. Persistent Truffle engine caching was unavailable on this CE/HotSpot
  configuration.
  [GraalVM Engine API](https://www.graalvm.org/25.0/javadoc/sdk/org/graalvm/polyglot/Engine.html#storeCache(java.nio.file.Path))
- **Effects and interop.** The measurements did not isolate continuation frame walking,
  member resolution or conversion costs.
- **Compile-immediately profile.** Graal rejected some large roots with
  `Code installation failed: code is too large`. Ordinary tiering passed the runtime tests.
