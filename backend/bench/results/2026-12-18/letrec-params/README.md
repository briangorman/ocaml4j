# Key parameters of a copy's `let rec` functions

Follow-up to [Task 6's key part](../table-keys/README.md). Base `90f5350` (`$out/base-t7`), HotSpot only (Temurin 25.0.5.1+2).

**Decision: commit.** The key part of Task 6 now matches a hand-written table with int keys. The rest of the gap to hand-specialized code is the payload.

## What was missing

Lambda's `map` and `shallow_map` pass a `let rec`'s functions by their bodies, never as `Lfunction` nodes. Two passes missed them:

- `Functor_inline.retag` did not move their locations, so they had no tag and no facts;
- `prove_params` did not look at them.

In `Hashtbl.Make (Int)` this left the keys of `find_rec`, `find_rec_opt`, `remove_bucket`, `retrieve_bucket` and `mem_in_bucket` boxed. Every `replace` and `remove` boxed its key to call them, and so did `find` after the third cell of a chain. Both passes now handle `Lletrec`.

## Measurements

[tables.csv](tables.csv), from `python3 backend/bench/functors/tables.py --base $out/base-t7 --forks 4 --iters 24` (the [integer workload](../../../programs/hashtbl.ml)):

| Variant | ms, median (range) | MB/iteration |
|---|---:|---:|
| `Hashtbl.Make (Int)`, base | 34.01 (33.85–34.14) | 17.3 |
| `Hashtbl.Make (Int)` | 33.20 (33.06–33.46) | 15.8 |
| User functor, no constraint, base | 34.02 (33.76–34.16) | 17.2 |
| User functor, no constraint | 33.23 (33.02–33.28) | 15.7 |
| Hand-specialized, int keys and payloads | 28.52 (28.45–28.61) | 10.9 |

The ranges do not overlap: −2.4%, 1.5 MB less per iteration.

### Where the rest of the gap is

[hand-variants.csv](hand-variants.csv) is the same user functor specialized by hand, from `buckets.py --user-only` (3 forks, 24 iterations, HotSpot), compiled by the base:

| Hand variant | ms, median (range) | MB/iteration |
|---|---:|---:|
| No constraint (the compiler's proof of keys) | 33.91 (33.85–34.34) | 17.2 |
| `int` keys | 33.32 (33.24–33.46) | 15.7 |
| `int` keys and payloads | 28.72 (28.47–29.01) | 10.9 |

The compiler now produces what the `int` keys variant does. The remaining 4.7 ms, 14%, comes from the payload:

- `replace` boxes each value;
- `find` returns an `Object` that the caller unboxes.

The generated code differs from the hand-specialized version only in the `data` field and these boxes.

## Tests

`backend/compiler-test.sh` now also checks `find_rec…$u(long key` and `retrieve_bucket…$u(long key` in the `Int` copy.

`compare.py --vms hotspot` against the base: suite geometric mean 1.002, AWFY 0.996 ([suite](suite.txt), [AWFY](awfy.txt)).

- Every change above 2% has overlapping ranges.
- `objects` allocates 61.0 → 89.8 MB. Its allocation alternates between these two values across earlier runs whose classes were unchanged.
- DeltaBlue, which uses a hash table functor, allocates 13.0 → 11.6 MB.

Release checks: compiler integration, differential tests (87/87) on GraalVM and HotSpot, emitter, incremental, dynlink, harness, the self-hosting fixpoint (stage 4 = stage 3) and `mvn verify` passed. The upstream suite failed once on `ephetest3`, the weak-table GC statistics test that also failed during Task 5, and passed on rerun.
