# Nested functor imports

Task 1. Base `5dde4ee`. Candidate: the same revision with the [nested import prototype](../../../functors/nested.patch) integrated into `backend/functor_inline.ml`. GraalVM CE 25.0.2+10.1 and Temurin 25.0.5.1+2. One quiet machine, run serially.

**Decision: merge.** The fix changes only user functors whose definition is reached through another functor. The standard library, the 25 bench-suite programs and AWFY compile to byte-identical classes with and without it. Suite and AWFY timing differences are therefore noise.

## Regression

`backend/compiler-test.sh` compiles the [Ranked wrappers](../../../functors/wrappers) through an interface and requires one remaining call, for the `[@inlined never]` application. The base compiler leaves three calls; output matched native code in both cases. Three cases must still stay calls:

- a chain whose middle unit's `.cmx` is missing,
- a functor of two copies of a body that fits the 6,000-node limit for one application once but not twice. The control applies the same body once and is expanded,
- an `[@inlined never]` application inside the chain.

## Shortest paths

[nested.csv](nested.csv), from `python3 backend/bench/functors/nested.py --base BASE` (direct emitter, four forks, 32 iterations, median of the second half):

| VM | Base ms | Fix ms | Change | Bytes/iteration |
|---|---|---|---:|---|
| GraalVM | 20.37 (20.27–20.77) | 19.92 (19.56–21.22) | −2.2%, ranges overlap | 5.43 MB → 5.10 MB |
| HotSpot | 28.63 (28.54–29.13) | 27.19 (27.00–27.35) | −5.0% | 5.03 MB → 4.98 MB |

## Release checks

Compiler integration and differential tests (83/83) passed on both VMs. The emitter, incremental, dynlink and harness tests passed, as did the self-hosting stage 3/4 fixpoint and `mvn verify` (97 tests). In the upstream suite only `weak-ephe-final/ephetest3` differed. It is listed as flaky in `tests/testsuite/expected-failures.txt`. Over 20 alternating runs each, both builds printed the 1,024-bucket statistics 8 times and the 2,048-bucket statistics 12 times.

## Suite and AWFY

`compare.py --forks 3`, 40 iterations for the suite and 100 for AWFY: [suite.txt](suite.txt), [awfy.txt](awfy.txt), per-fork data in the CSV files. Geometric means: suite 1.014 GraalVM, 1.017 HotSpot; AWFY 1.004 GraalVM, 0.994 HotSpot. The code is identical, so these show the noise of one run: individual programs differ by up to 4% with separated ranges and up to 43% (jsoncli on GraalVM) with overlapping ones.

```bash
python3 backend/bench/compare.py --save "$out/base"          # at 5dde4ee
python3 backend/bench/compare.py --base "$out/base" --only suite --forks 3 --iters 40 --csv suite.csv
python3 backend/bench/compare.py --base "$out/base" --only awfy --forks 3 --iters 100 --csv awfy.csv
python3 backend/bench/functors/nested.py --base "$out/base" > nested.csv
```
