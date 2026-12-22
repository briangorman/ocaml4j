# Functor applications expanded

The baseline is b7b097e, and "buffers" is the [previous step](../havlak-buffers/README.md) (76be142). Benchmark sources are unchanged.

| Havlak | b7b097e | Buffers | Functors | Time saved by this step | In total |
|---|---:|---:|---:|---:|---:|
| GraalVM | 50.46 ms | 41.91 ms | 38.54 ms | 8% | 24% |
| HotSpot | 48.53 ms | 42.73 ms | 41.19 ms | 4% | 15% |

Medians of three processes, each the median of its last 50 of 100 iterations ([paired runs](paired.csv), order reversed in the second round). Allocation did not change (196 MB per iteration).

| Other programs | GraalVM | HotSpot |
|---|---:|---:|
| AWFY CD (against buffers) | 0.82× | 0.88× |
| mapfunctor, `Map.Make (Int)` (against b7b097e) | 0.90× | 0.96× |

Two processes per build for CD, five for mapfunctor.

## What changed

Closure never inlines a function that defines functions, so `Map.Make (K)` was always a call. Its functions reached `K.compare` through their environment, and the program called them as unknown closures. [functor_inline.ml](../../../../functor_inline.ml) expands the application in Lambda, before Closure. The argument is then a known block, the instance's functions are toplevel ones, and all these calls are direct.

- It works across units. Functor bodies travel in the `.cmx` with the other facts, and are found by the label in Closure's own approximation, so aliases and signatures need no special case.
- It applies only to toplevel applications of closed functors whose body just defines things. A body that can raise stays a call, as its frame would be missing from the backtrace. `[@inlined never]` is respected.
- Nothing is specific to Som: the standard library's Map, Set, Hashtbl, Ephemeron and Weak functors are all exported this way.

`Array.make` sites of variant types are now exported too. Without them the copied `remove_all` made its buckets as a `long[]` first (7 MB more per iteration). Exporting polymorphic sites as well made fannkuch take twice as long, because an inlined `Array.init` then boxed its ints, so they are not.

## Cost

Each use of `Map.Make` or a similar functor adds about 80 KB of classes. A program with five took about 10 ms longer to start (268 against 259 ms, medians of eight). One application is limited to 6,000 Lambda nodes and one unit to 30,000; beyond that they stay calls. Unused functions of an instance are still emitted.

## What is left in Havlak

The hand-written dictionary saved 13% and 12%. It also used `int` hashes, unboxed values and no `option` from `at`. The hand-written node and finder records saved 4% and 9% with 32-bit fields, `null` for `None`, and one object for records of more than 8 fields. Those need proofs that a value's range or an option's identity cannot be observed, or record classes generated per program. Neither is started.

## Checks

81 differential tests, compiler integration, emitter verification and self-hosting pass, and all five Havlak sizes verify on both VMs. Other AWFY and standalone programs are within noise; the ones that stood out in two runs did not in five. New test: [functor_expansion.ml](../../../../../tests/ocaml/basic/functor_expansion.ml) (evaluation order, state and exceptions per instance, effects, signatures, recursive modules, backtraces).

The upstream suite has 415 passes instead of 416. The difference is `weak-ephe-final/ephetest3.ml`, whose table size depends on when the collector clears ephemerons. Run alone, it differs from the reference in 39 of 60 runs at 76be142 and 44 of 60 now.
