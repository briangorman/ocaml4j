# Typed fields, options without blocks, calls across units

The baseline is 0c5e94e, the [functor step](../functors/README.md). Benchmark sources are unchanged.

| Havlak | 0c5e94e | Now | Time saved | Scala 3 | Against Scala, before and now |
|---|---:|---:|---:|---:|---:|
| GraalVM | 37.67 ms | 34.42 ms | 9% | 21.50 ms | 1.75× → 1.60× |
| HotSpot | 39.06 ms | 35.96 ms | 8% | 20.54 ms | 1.90× → 1.75× |

Medians of three processes, each the median of its last 50 of 100 iterations ([paired runs](paired.csv), order reversed in the second round). Allocation fell from 196 to 183 MB per iteration.

## Other programs

39 other programs, three processes per build ([all runs](programs.csv)); the ones that stood out were repeated with five ([repeats](repeats.csv)). Below 1 is faster.

| Program | GraalVM | HotSpot |
|---|---:|---:|
| jsoncli (repeated) | 0.67× | 0.80× |
| parallelwordcount | 0.90× | 0.78× |
| CD (repeated) | **1.02×** | 1.01× |
| polylist (repeated) | 1.00× | **1.03×** |
| Geometric mean, with Havlak | 0.98× | 0.98× |

The slowdowns of CD on GraalVM and polylist on HotSpot are small but repeat. Their cause is not known. DeltaBlue varies too much between processes to say. Starting a program (164 ms) and compiling Havlak (88 ms) take as long as before. The runtime jar grew from 1.75 to 2.11 MB, for the record classes.

## What changed

Nothing is specific to Havlak or Som.

- **Options in record fields.** A typed record's option field holds the `x` of `Some x` without its block ([option_fields.ml](../../../../option_fields.ml)). A match reads `x` directly. Any other reader gets the option, made once and kept in the field, so it is the same value each time. An int or a one-field block keeps its `Some`, as it could be mistaken for an option.
- **Records of 9 to 12 fields** are one object with unboxed int fields (`TRec.L<p>_<l>`). Before, they were a block with an overflow array.
- **Functions returning options** have a second version for callers that only match the result ([option_return.ml](../../../../option_return.ml)). It returns `x`, or Java's null for `None`.
- **Calls across units** pass ints and floats unboxed. The signatures travel in the `.cmx`.
- **Equality functions as arguments.** A call that tests two values with `( == )`, `Int.equal` or the like does it in place.
- **Array lengths** read several times by one condition are read once (`load_cse.ml`, removed on 2026-12-18 in `90a8e0a`: no measurable effect).

## What is left in Havlak

Edits of the generated code by hand, replacing all three parts (Vector and Set, dictionary, records), took 23.6 and 21.5 ms: about Scala's time. The gap to that is mostly things these edits assume and the compiler cannot prove:

- A buffer's storage is always an array of references, so no test for its kind at each access.
- A dictionary's values are never arrays or options held without a block. `'a` hides it.
- Ints fit in 32 bits. Trying that with an overflow path was slower.
- A function passed as an argument returns without deferring a tail call. Keeping that, and testing the layout of large records, costs about 1 ms on HotSpot against a prototype without them.

## Checks

83 differential tests, compiler integration, emitter verification, incremental and dynlink tests pass, and the self-hosted compiler reaches its fixpoint. All five Havlak sizes verify. The upstream suite has 415 passes and 29 failures, as at 0c5e94e; the one not on the expected list is again `weak-ephe-final/ephetest3.ml`, which depends on when the collector runs. The full `mvn verify` passes.

Self-hosting found a bug that the tests had missed. In `Some (f x)` the call is not a tail call, but the second version first made it one, and a call it deferred escaped its callers. [option_results.ml](../../../../../tests/ocaml/basic/option_results.ml) now covers it. [option_records.ml](../../../../../tests/ocaml/basic/option_records.ml) covers identity, comparison, copies, Marshal, Obj, abstract types, `let rec` and domains.

`compare.py` compiled its baseline with the current runtime's primitive table. Saved builds now keep their own.
