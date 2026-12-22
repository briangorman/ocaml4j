# Int arrays in functor copies

Task 5, against `56d013a` ([key facts](../key-facts/README.md)). HotSpot only (Temurin 25.0.5.1+2).

**Decision: merge the user-functor part.** A heap functor storing `O.t array`, applied to an int type, now runs as fast as the same heap written for ints: 1.43× → 0.98× the time, and 4.0× → 1.0× the bytes. `Pqueue.MakeMin (Int)` is unchanged at 2.5×, for the reasons given below.

## What changed

The facts of [the previous step](../key-facts/README.md) now cover arrays of a parameter's type.

- The functor's unit exports, beside the fields typed `O.t`, those typed `O.t array`. It also exports every array access whose array is of that type, as `#p` lines.
- In a copy where `O.t` is proven an int:
  - such a field is no longer a polymorphic buffer's bare `Object[]` (Raw_storage), but an ordinary array. `Array.make n x` with an int `x` gives a `long[]`.
  - The copy's accesses to such arrays are int accesses (`Rt.ageti`/`aseti`), and storing a value counts as an int use.
  - A parameter proven an int by such a store, or by a typed field, is unboxed even where another use needs a box. Here that is the `x` passed to `Array.make` when the heap grows.
- Everywhere, the value stored by an int array write counts as an int use, so `infer_ints` can unbox a parameter that only goes there.

`ageti` and `aseti` accept any storage, so a wrong guess about storage costs speed but not correctness. An alias of the array, and generic access through `Obj`, `Marshal`, `compare` or `hash`, see an ordinary int array.

## Pqueue

`Pqueue.MakeMin` keeps its elements in a `Dynarray`, an ordinary polymorphic module whose functions stay calls into the standard library. Its slots share one `Object[]` with a dummy marker block, which detects empty slots, so they cannot be a `long[]`. Specializing it would mean cloning `Dynarray`'s functions for int elements, with another empty-slot representation: general function cloning, which the plan leaves as an experiment. Not attempted.

## Measurements

[abstraction.txt](abstraction.txt) (4 forks × 32 iterations, ratio to the hand-specialized heap):

| | Before | After |
|---|---:|---:|
| Heap functor, same unit | 15.78 ms, 1.44×, 8.5 MB | 10.81 ms, 0.98×, 2.1 MB |
| Heap functor, another unit | 15.73 ms, 1.43×, 8.5 MB | 10.91 ms, 0.99×, 2.1 MB |
| `Pqueue.MakeMin (Int)` | 27.33 ms, 2.49× | 27.37 ms, 2.48× |

`compare.py --vms hotspot`, base `56d013a`: suite geometric mean 1.002, AWFY 0.991 ([suite](suite.txt), [AWFY](awfy.txt)).

- bdd's code changed, and it took 0.969× the time (ranges apart).
- parallelwordcount (1.055×) and fannkuch (1.017×) had separated ranges with byte-identical code and standard library, so those differences are noise. So did printf (0.942×), Towers (0.911×) and the small AWFY differences.

## Tests

- [`tests/ocaml/basic/functor_queue.ml`](../../../../../tests/ocaml/basic/functor_queue.ml), differential against native OCaml, covers:
  - min and max heaps with duplicates and extreme ints;
  - empty pops, copying, clearing, and regrowth over 1000 elements;
  - an out-of-bounds index;
  - a write through an alias of the storage;
  - `Marshal`, `Obj` and `Hashtbl.hash` of the array;
  - a string instance, and `Pqueue.MakeMin (Int)`.
- `backend/compiler-test.sh` checks that a separately compiled stack functor over `O.t array` has `push…$u(Object, long` and `Rt.aseti` for `Int`, and `Rt.rawSet` for `String`.

Release checks:

- compiler integration and differential tests (86/86) on GraalVM and HotSpot;
- the emitter, incremental, dynlink and harness tests;
- the self-hosting fixpoint, and `mvn verify`.

The upstream suite failed only the flaky `weak-ephe-final/ephetest3` (see [key facts](../key-facts/README.md#tests)).
