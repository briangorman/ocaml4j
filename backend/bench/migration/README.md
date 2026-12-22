# JVM emitter baseline

> **Historical.** The `ir-java` and `class` emitters measured here were removed on December 16, 2026.
> `ocamljc` now writes every class directly.

December 15, 2026 · macOS arm64 · GraalVM CE 25.0.2 · OCaml 5.5.2

The prototype emitted 11 methods in 10 companion classes on AWFY and still used
javac for module wrappers. Compile times were effectively tied. Sieve took 13.5%
longer with direct emission and showed a similar regression with the Java writer
for the same IR. Both used long induction variables and checked array helpers
where the original emitter also produced a guarded narrow loop. This comparison
could not isolate the cost of the class writer.

## Isolated comparison

Run `python3 backend/bench/emitters.py --only Sieve Mandelbrot --iterations 40 --forks 3`.
[Samples](isolated.json) include all iterations, allocation and GC measurements.
The three columns use the same compiler and standard library.

| Measurement | Java | IR Java | Direct + Java |
|---|---:|---:|---:|
| ocamljc, median of 5 (ms) | 167.1 | 167.4 | 168.1 |
| Fresh javac, single run (ms) | 932.3 | 962.2 | 941.8 |
| In-process javac, median of last 4 of 8 (ms) | 233.8 | 229.5 | 232.4 |
| Java source bytes | 644262 | 645807 | 641148 |
| Class bytes | 646375 | 647883 | 648537 |
| Classes | 424 | 424 | 434 |
| Methods including adapters | 1621 | 1621 | 1632 |
| Sieve (ms) | 29.00 | 33.19 | 32.92 |
| Mandelbrot (ms) | 20.21 | 20.01 | 20.01 |

Runtime uses the median of three process medians over the last 20 iterations.
All modes allocated about 4.82 GB per Sieve process (5 ms median GC) and
16.5 MB per Mandelbrot process (0 ms median GC).

The four-unit project fixture, timed once with standalone javac, took
1105 ms empty, 119 ms unchanged, 456 ms after a dependency edit, 600 ms for
a fresh reference build, 739 ms adding a module and 444 ms editing the leaf.
These samples exclude Dune. See [commands and methodology](../../README.md#measuring-emitters).

## Coverage and limitations

- [General suite](general.txt) includes 24 programs, 10 iterations each.
  [Peer suite](peers.md) covers 17 cases, 10 iterations and three fresh CLI launches.
- [AWFY baseline](awfy.md) covers 14 workloads on the original Java emitter
  with 30 iterations. Native ocamlopt failed NBody's exact-result check,
  so that comparison is excluded. A separate 20-iteration sweep verified
  all 14 workloads on all three paths with Graal and C2 on the same JDK.
- [Renaissance](renaissance.md) used five repetitions per case. The
  self-host build overlapped this run and the three-way AWFY sweep, so use
  them for coverage and repeat in isolation before drawing speed conclusions.
- The bootstrapped self-host build took 910 seconds under shared load. Its
  final stage took 27 seconds for 202 compiler-libs units and compiler sources
  to Java, plus 11 seconds for javac. The resulting compiler directly emitted
  a Fib companion. The native stage-one shortcut failed with inconsistent
  Stdlib interface digests. The regular bootstrap succeeded.

## Guarded loops and closure adapters

The [follow-up samples](guarded.json) use the same isolated command and
machine. Compare modes within the run. The compiler now emits 21 method
bodies, 354 adapters (708 methods counting constructors), and one initializer
dispatcher directly. Per-unit initialization bodies remain Java.

| Measurement | Java | IR Java | Direct + Java |
|---|---:|---:|---:|
| ocamljc median (ms) | 171.2 | 185.1 | 189.5 |
| Warm javac median (ms) | 215.4 | 223.6 | 194.7 |
| Generated Java bytes | 644262 | 646676 | 608988 |
| Sieve (ms) | 29.15 | 26.80 | 26.48 |
| Mandelbrot (ms) | 20.11 | 20.02 | 20.28 |

Sieve improved with guarded index casts and reduced wrapping. The extra
compiler work roughly offsets the warm javac savings. The two runtime cases
do not establish a suite-wide speedup.
