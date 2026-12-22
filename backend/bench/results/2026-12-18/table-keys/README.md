# Int keys in hash table copies

Task 6, the key part. Base `2943d93`, HotSpot only (Temurin 25.0.5.1+2).

**Decision: commit as the safe subset.**

- `Hashtbl.Make (Int)` and a separately compiled user table functor allocate 62% less: 45.3 → 17.4 MB per iteration.
- Time does not improve: 34.25 → 34.78 ms, with overlapping ranges.
- The plan's decision test (half of the gap to hand-specialized code, here about 8%) is therefore **not met on time**. The remaining gap is the payload, which this change does not touch.
- The suite and AWFY are unchanged, and every release check passes, the upstream suite included.

## What changed

- **Record sites read the type at the site.** A record site's fields are matched against the record's type at that site, with the declaration's parameters replaced by that type's arguments. A Hashtbl bucket, `Cons of { mutable key : 'a; … }`, has key type `H.t` wherever `MakeSeeded` builds or matches one.
- **Facts pass through argument structures.** A functor application whose argument defines a type equal to an enclosing functor's parameter type is recorded as `t?H/123.t`. `Hashtbl.Make (H)` is `MakeSeeded (struct type t = H.t … end)`. Where the enclosing copy has the fact, the inner copy gets it. Other units' applications come from new `#A` lines in the `.cmx`.
- **Parameters can be proven.** A parameter of a functor parameter's type, like `find`'s `key : H.t`, is recorded by its function's location and exported as `#V` lines. A Lambda pass after functor expansion (`prove_params`) makes it an int in a copy where the type is one, so callers pass it unboxed.

In the copy for `Int`:

- buckets are `TRec1_R3_1` with a `long` key;
- `find`, `replace`, `mem` and `remove` take `long key`;
- keys are compared without unboxing.

`resize`, `copy` and the polymorphic functions outside the functor read these cells through the generic fallback. A `String` copy keeps `Block3`.

## Payloads: not done

The plan asks for int payload fields only for individually proven tables. A copy's functions are shared by all its tables, and other units can call them with other payloads. Making `data` a `long` would therefore need either:

- a proof over the whole program that every table of the copy stores ints, which a separate compilation cannot give; or
- a second copy of the functions per payload type, chosen by the table's type at each call. Mixed layouts are readable everywhere, since readers test the class.

The second is the next experiment. It is where the remaining 6 ms, and the plan's estimated 5–10%, are.

## Measurements

[tables.csv](tables.csv), from `python3 backend/bench/functors/tables.py --base $out/base-t6 --forks 4 --iters 24`, which:

- builds each variant with its own compiler, standard library and runtime;
- checks the output against native OCaml;
- times the [integer workload](../../../programs/hashtbl.ml): 200,000 replaces, 1,000,000 finds and 100,001 removes.

| Variant | ms (range) | MB/iteration |
|---|---:|---:|
| `Hashtbl.Make (Int)`, base | 34.25 (33.37–37.27) | 45.3 |
| `Hashtbl.Make (Int)` | 34.78 (34.46–34.81) | 17.4 |
| User functor, no constraint, base | 37.37 (34.10–40.85) | 45.2 |
| User functor, no constraint | 34.62 (34.48–34.87) | 17.3 |
| Hand-specialized, int keys and payloads | 28.60 (28.51–30.43) | 10.8 |

`compare.py --vms hotspot`: suite geometric mean 0.999, AWFY 1.006 ([suite](suite.txt), [AWFY](awfy.txt)). The AWFY changes above 2% have overlapping ranges, and the benchmarks' classes differ from the base only in embedded paths:

- Towers 1.090;
- Havlak 1.056;
- DeltaBlue 0.946.

## Tests

- [`tests/ocaml/basic/hashtbl_keys.ml`](../../../../../tests/ocaml/basic/hashtbl_keys.ml) now also covers, from one functor:
  - int, option and string payloads, `None` then `Some`, and `add` shadowing;
  - `min_int` and `max_int` keys;
  - copy, removal and `filter_map_inplace` while iterating over another table;
  - custom equality (keys modulo 7);
  - the tables through the generic `Hashtbl` and `Marshal`;
  - `reset`, and a `String` table.

  The test's `Int` tables use `TRec1_R3_1`.
- `backend/compiler-test.sh` checks the `Int` copy's `new TRec1_R3_1(0, key_` and `find…$u(Object h, long key`, and the `String` copy's `Block3`.

Release checks: compiler integration and differential tests (87/87) on GraalVM and HotSpot, emitter, incremental, dynlink, harness, the self-hosting fixpoint, the upstream suite and `mvn verify`.
