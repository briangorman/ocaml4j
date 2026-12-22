# Floats in inlined polymorphic folds

The float counterpart of `infer_ints`, after [Task 5](../queue-storage/README.md). Base `19787b1`, HotSpot only (Temurin 25.0.5.1+2).

**Decision: merge.** A polymorphic `fold_array` inlined with a float callback now runs as fast as the hand-specialized float loop: 36.8 → 12.5 ms, and 243.6 → 2.7 MB per iteration. The suite and AWFY are unchanged.

## What changed

A new pass, `infer_floats` in `backend/ocamljc.ml`, runs after `infer_ints`:

- **Element reads.** An element of a polymorphic array, read in a `let` and used as a float before any effect, is read as a double. It is read with `Rt.agetd`, new in core:
  - it takes a `FloatBlock`'s double without a box;
  - it unboxes any other storage's element, including a float record seen as an array.
- **Accumulators.** A mutable local (a `ref` that Simplif turned into a variable) becomes a Java `double` when:
  - every value it receives is a float: a constant, a float primitive, a call that returns a double, or a double variable;
  - every use takes a double: a float operand, a float parameter, a store into a float array, an assignment to a double, or an alias used only in those ways. Its value at the end of its `let` may also be boxed once there.
- The two kinds of candidate are solved together, by removing candidates until none changes.

A local that the loop also passes where a value is expected keeps its box. That is per iteration, as before.

## Measurements

[abstraction.txt](abstraction.txt) (4 forks × 32 iterations):

| Fold | Before (ms, MB/iteration) | After |
|---|---:|---:|
| Same unit | 36.84, 243.6 (2.68×) | 12.51, 2.7 (0.91×) |
| Another unit | 36.80, 243.6 (2.67×) | 12.53, 2.7 (0.91×) |
| Hidden callback | 73.67, 1008.8 | 73.55, 1008.8 (unchanged: unknown callback) |
| Specialized | 13.77, 2.7 | 13.78, 2.7 |

`compare.py --vms hotspot`, base `19787b1`: suite geometric mean 1.002, AWFY 0.997 ([suite](suite.txt), [AWFY](awfy.txt)).

- The standard library's classes are byte-identical to the base.
- DeltaBlue (1.022×) differs only in embedded source paths, so that difference is noise. So are exceptions (0.984×), hamming and Storage.

## Tests

- [`tests/ocaml/basic/float_folds.ml`](../../../../../tests/ocaml/basic/float_folds.ml), differential against native OCaml, covers:
  - array literals, `make`, `init`, `of_list`, `sub`/`append`, empty arrays, and a float record seen as an array;
  - NaN and infinities;
  - a checked read out of bounds;
  - a maximum, and a GADT-refined element;
  - an exception from the callback;
  - an accumulator also kept in a list;
  - the same fold used for strings.
- `backend/compiler-test.sh` checks that an inlined fold uses `Rt.agetd` and a `double` accumulator with no `Double.valueOf` in its loop, and that a loop that conses the accumulator keeps an `Object` one.

Release checks:

- compiler integration and differential tests (87/87) on GraalVM and HotSpot;
- the emitter, incremental, dynlink and harness tests;
- the self-hosting fixpoint, and `mvn verify`.

The upstream suite failed only the flaky `weak-ephe-final/ephetest3`.
