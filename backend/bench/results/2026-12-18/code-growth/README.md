# Bounding code growth from functor copies

Task 7. Base `63a704c`, HotSpot only (Temurin 25.0.5.1+2).

**Decision: merge.**

- When the unit's interface hides a functor copy, only the functions the unit uses are kept. Five hidden `Map.Make` copies go from 490.7 KB, 403 classes and 1,440 methods to 51.0 KB, 33 classes and 152 methods.
- The standard library is 5.4% smaller: 6.56 → 6.20 MB of classes, 294 fewer.
- Throughput, latency and RSS are unchanged.

## Measured before the change

[growth-before.csv](growth-before.csv), from `python3 backend/bench/functors/growth.py`. Each copy of `Map.Make (K)` used for `add` and `find` costs about 106 KB of classes, 80 classes and 306 methods, against `[@inlined never]`.

| Program | Copies kept as calls | Copies expanded |
|---|---:|---:|
| 1 application | 5.3 KB | 111.6 KB |
| 5 applications | 11.6 KB | 490.9 KB |

- Compile time rises from 0.2 to 0.4–0.6 s for five copies.
- Fresh-process latency is within noise (about 200 ms), because classes load lazily.
- Peak RSS rises by up to 2.4 MB.

Copies escaped as first-class modules behave like plain ones. Stateful generative functors cost little: 31 KB for five.

## What changed

`prune_modules` in `backend/ocamljc.ml` is a Lambda pass after functor expansion.

- A module that the interface hides still has a slot in the unit's global block, at or after the coercion's length.
- Only this unit's code reads that slot. Copies of that code inlined into other units read only what this unit's own code reads.
- Where every read of such a slot, or of a let-bound module block, is a field read, the block's unused pure fields become `0`. Pure fields are variables, constants, functions and field reads.
- Functions that nothing then refers to are dropped, found by reference counts. Recursive groups go only as a whole.

The pass keeps:

- effects, such as a copy's initialization;
- generative exceptions and other values;
- everything in units without an interface, and every slot that is used as a whole value, such as a first-class module or a functor argument.

## After

[growth.csv](growth.csv), 7 fresh processes each:

| Program | Bytes | Classes | Methods | Latency | RSS |
|---|---:|---:|---:|---:|---:|
| Hidden, 1 copy, before | 111.6 KB | 83 | 317 | 202.6 ms | 71.9 MB |
| Hidden, 1 copy, after | 17.7 KB | 9 | 60 | 198.0 ms | 71.7 MB |
| Hidden, 5 copies, before | 490.7 KB | 403 | 1,440 | 210.1 ms | 73.7 MB |
| Hidden, 5 copies, after | 51.0 KB | 33 | 152 | 199.8 ms | 71.7 MB |

The plain, escaped and stateful programs are unchanged, as intended.

`compare.py --vms hotspot`: suite geometric mean 0.999, AWFY 0.993 ([suite](suite.txt), [AWFY](awfy.txt)).

- hashtbl is at 1.018×, but its candidate range (33.23–38.19) overlaps the base. It allocates 1.6 MB less.
- AWFY's classes do not shrink: its programs have no interfaces. Their bytes differ only by the longer build path embedded in each class.

## Tests

`backend/compiler-test.sh` builds a unit whose interface hides:

- five `Map` copies;
- two copies of a functor that prints at initialization and holds its own `Map` copy;
- two copies of a generative functor with state and an exception.

It also exports one `Map` copy. With both emitters the output matches native OCaml: initialization order, separate counters, and an exception from one copy not caught by the other's handler. Only the exported copy keeps `filter`, `partition`, `union` and `to_seq_from`.

Release checks:

- compiler integration and differential tests (87/87) on GraalVM and HotSpot;
- the emitter, incremental, dynlink and harness tests;
- the self-hosting fixpoint, the upstream suite and `mvn verify`.
