# Pqueue over Dynarray, and shortest.ml in the suite

The two open items of Task 5 of the functor specialization plan, at `5d5344c`. HotSpot only (Temurin 25.0.5.1+2).

**Decision:**
- `shortest.ml` is in the suite.
- Unboxed storage for `Pqueue`/`Dynarray` is not done: it would save about a third on code like this, but it needs function cloning and a different `Dynarray` implementation, and no benchmark in the suite or AWFY uses either module.

## shortest.ml

[`backend/bench/programs/shortest.ml`](../../../programs/shortest.ml) runs Dijkstra on a deterministic graph of 65,536 vertices with `Pqueue.MakeMin (Int)`. `compare.py` picks it up with the suite (`--only shortest` or `--only suite`).
- **Output:** it matches native OCaml: 112,482 pops, digest 182314816, distance sum 28605373.
- **Time:** about 27.9 ms on HotSpot against 25.4 ms native.
- **Allocation:** about 4.0 MB reclaimed per run (`compare.py`'s GC-log measure), including the 0.5 MB distance array. That leaves about 31 bytes per add-and-pop pair: the boxed element and the array's growth.

## Where Pqueue's time goes

[run.sh](run.sh) `24 3` runs the same Dijkstra through four queues, with three HotSpot processes each. Every output matched native OCaml. Median ms of the second half of 24 iterations ([results.txt](results.txt)):

| Queue | HotSpot | native |
|---|---:|---:|
| [`Pqueue.MakeMin (Int)`](pqueue.ml) | 27.8–28.2 | 25.9 |
| [Pqueue's algorithm, generic storage](pq_generic_storage.ml) | 25.0–25.7 | 25.1 |
| [Pqueue's algorithm, storage typed by the functor parameter](pq_int_storage.ml) | **18.7–18.8** | 24.9 |
| [Hand-written int heap](hand_written.ml) | 10.9–11.0 | 10.1 |

- **Against native OCaml:** compiled `Pqueue` is within 10% of native. Native's own `Pqueue` takes 2.6× its hand-written heap, so most of the gap to hand-written code comes from `Pqueue`'s code, not from this compiler.
- **What unboxed storage is worth:** int-typed storage takes `Pqueue`'s algorithm from 25–28 ms to 18.8 ms, the 25–35% the plan estimated. With int-typed storage, the compiler (since [queue-storage](../../2026-12-18/queue-storage/README.md)) stores the elements in a `long[]` and reads them as ints through the sifts.
- **What remains:** the rest, 18.8 against 11.0 ms, is Pqueue's algorithm itself, the same on native:
  - bounds-checked `get`/`set` calls;
  - `lt` reading both children before the smaller one is read again;
  - a `Some` for every pop.

## Why the storage is not specialized

`Pqueue.MakeMin` stores its elements in a `Dynarray`. Two things stop the elements being a `long[]`:
1. **Dynarray's functions are not part of the copy.** They are polymorphic functions of another module, outside the functor, so its copy for `Int` calls the standard library's generic code. Specializing them means cloning them into the copy with the int fact. That is general function cloning, which the plan keeps as an experiment.
2. **Empty slots share the array.** Dynarray marks its empty slots with a dummy block stored in the same array (`Dummy.Array.make`), so even a cloned `Dynarray` could not use a `long[]` without another representation of empty slots. That means changing the standard library's implementation for the JVM, which the plan's constraints rule out (no OCaml fork).

The gain would be limited to programs that keep ints (or floats) in a `Pqueue` or `Dynarray`. No program in the suite or AWFY does, so it would not move either geometric mean. The 1.59× AWFY ratio to Java needs gains in other places.
