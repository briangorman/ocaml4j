# Int keys proven per functor copy

The measurement checkpoint and Tasks 3–4, against `bb4f0aa` (Task 2). HotSpot only (Temurin 25.0.5.1+2) from this point, at the user's request. One quiet machine, run serially.

**Decision: merge.** `Map.Make (Int)` and user-defined tree functors applied to an int type now run as fast as the same code written for ints. mapfunctor takes 0.856× the time, and polymorphic folds over int arrays 0.66×. The suite and AWFY are unchanged.

## Measurement checkpoint

[abstraction.py](../../../functors/abstraction.py) runs each workload generically and hand-specialized for its types (sources in [abstraction/](../../../functors/abstraction/)). It compiles with the direct emitter, checks the output against native OCaml, and runs 4 forks of 32 iterations. The harness is with the uncommitted investigation scripts: it needs `probe.py` and the `timings` helper of a pending `run.py` change.

| Workload, ratio to its specialized version | Before: time | bytes | After: time | bytes |
|---|---:|---:|---:|---:|
| Folds, known callback | 4.02× | 261× | 2.68× | 90× |
| Folds, callback of another unit's fold | 3.95× | 261× | 2.69× | 90× |
| Folds, callback hidden by `Sys.opaque_identity` | 5.32× | 365× | 5.35× | 374× |
| Heap functor, same unit | 1.43× | 4.0× | 1.44× | 4.1× |
| Heap functor, another unit | 1.42× | 4.0× | 1.43× | 4.1× |
| `Pqueue.MakeMin (Int)` | 2.45× | 2.3× | 2.49× | 2.4× |
| Map functor, another unit | 0.96× | 0.66× | 1.00× | 1.00× |
| `Map.Make (Int)` | 0.97× | 0.66× | 0.98× | 1.00× |

[Before](abstraction-before.txt) · [after](abstraction-after.txt) · per-fork CSVs alongside.

The map numbers before the change are misleading. The hand-specialized map was *slower* than the generic one (100.9 vs 97.6 ms) and allocated 233 vs 154 MB: the inline-record node `Node of { l; v : int; d; r; h : int }` was a `Block5`, and every node copy boxed its int key again. In the generic copy the key is the caller's existing box. So typing keys first required typing constructor records, step 1 below. The specialized map then took 82–91 ms, and the generic copies match it.

The folds were already inlined at their call sites, with the callback called directly and unboxed. The remaining cost was generic storage access in the polymorphic body: every element read boxed. Step 3 removes this for int elements. Float elements and the float accumulator still box (243 MB per iteration). They need float inference, the next step for folds. The heap's cost is its `Dynarray` storage (Task 5).

## What changed

1. **Constructor records.** A constructor's inline record (`Node of { ... }`) is typed even when immutable, unlike other immutable records: no tuple or other constructor shares its shape. It is typed only when the typed object is no larger than the block, or when it has two int fields. With compressed references a `long` field takes 8 bytes where a reference takes 4, and `Block`'s sidecar fills the 4 bytes after the tag. So one int among five fields grows a node from 40 to 48 bytes. A boxed int is shared or cached when it is a height, and a fresh 16 bytes when it is a key. The rule types stdlib `Set` nodes (no growth), and maps and sets whose key is an int. It leaves generic `Map` nodes alone. Alone, this step measured suite 0.996 and AWFY 0.998 ([suite](inline-only-suite.txt), [AWFY](inline-only-awfy.txt)).
2. **Facts per copy.**
   - The typed tree gives each functor application the argument's types that are ints (`Int.t`, or `type t = int` in a structure). The type must be visible: a type made abstract by a signature gives no fact.
   - `Functor_inline` tags every location of such a copy by adding `tag × 2^40` to both `pos_cnum` and `pos_bol`. Lines, columns, backtraces and file names stay the same.
   - A functor whose own parameter is passed on (`Map.Make (K)` inside `Index (K)`, or the wrapper a signature adds) hands its facts to that inner expansion.
   - The functor's unit exports the record fields typed by a parameter (`v : Ord.t`) as `#P` site lines. Older readers ignore them.
   - At a tagged site whose fact covers the field, the layout makes it a `long`. Reads become int reads, and storing a value there counts as an int use for `infer_ints`. That is what unboxes `add`, `bal` and `create`.
   - A fact holds only for code carrying its tag, so it is sound by typing. Copies for other arguments, the functor's own body, and copies reached without facts all keep their earlier code.
3. **Polymorphic array reads used as ints.** `infer_ints` already reads a record field as an int when every use is one, before any effect. A generic array element now gets the same treatment: `Rt.ageti` instead of `Rt.arrayGet` and a cast. A polymorphic buffer's bare array (Raw_storage) keeps its reference read and cast, so code that was already typed is emitted byte for byte as before. A first version used `ageti` there and allocated a wrapper per read: Havlak 1.096×, +11 MB per iteration.

The allocation path now stores a value whose Java type is `long` in a long field whatever the block shape says. Copies only know the key's type from facts.

## Tests

- [`tests/ocaml/basic/functor_trees.ml`](../../../../../tests/ocaml/basic/functor_trees.ml), differential against native OCaml, covers:
  - old roots kept after replacement, removal and rebalancing;
  - ascending, descending and counting comparators, and `min_int` / `max_int` keys;
  - two payload types, and Set union, intersection and difference;
  - a string instance, and an abstract key;
  - a local functor applied to int and to string;
  - a functor applying `Map.Make` to its own parameter, for both types;
  - compare, hash, `Marshal` with sharing, and `Obj.field` / `Obj.dup`.
- `backend/compiler-test.sh` has generated-code checks, which fail on `bb4f0aa`. Separately compiled `Map.Make` over an int type stores `TRec1_R5_18` and has `add…$u(long`. `String` and an abstract key keep blocks. A tree functor's int and string copies get different layouts, and a functor applying `Map.Make` to its parameter gets the int layout for `Int` only.

Release checks all passed:

- compiler integration and differential tests (85/85) on GraalVM and HotSpot;
- the emitter, incremental, dynlink and harness tests;
- the self-hosting stage 3/4 fixpoint, and `mvn verify`.

The upstream suite under `-Ptestsuite-jvm` failed only `weak-ephe-final/ephetest3`, which is listed as flaky: its Hashtbl statistics depend on when the JVM collects. Over ten alternating runs of the compiled test, the baseline printed 1024 buckets five times and 2048 five times, and the candidate 1024 six times and 2048 four times.

## Suite and AWFY

`compare.py --vms hotspot`, base `bb4f0aa`, 3 forks, 40 iterations (suite) and 100 (AWFY): [suite.txt](suite.txt), [awfy.txt](awfy.txt), per-fork CSVs.

| | HotSpot |
|---|---:|
| Suite geometric mean | 0.993 |
| AWFY geometric mean | 0.993 |
| mapfunctor | 99.71 → 85.35 ms, 0.856× (ranges apart) |

Only `exceptions` (1.006×) otherwise has separated ranges. Of the AWFY units only Havlak's code changes, and only in where the same cast happens. Seven standard library classes change (`Set` among them). Earlier runs of identical code showed swings up to 9% (Towers, sieve) from bimodal forks.

```bash
python3 backend/bench/compare.py --save "$out/base-t2"          # at bb4f0aa
python3 backend/bench/compare.py --base "$out/base-t2" --only suite --vms hotspot --forks 3 --iters 40 --csv suite.csv
python3 backend/bench/compare.py --base "$out/base-t2" --only awfy --vms hotspot --forks 3 --iters 100 --csv awfy.csv
python3 backend/bench/functors/abstraction.py --forks 4 --iters 32 --csv abstraction.csv
```
