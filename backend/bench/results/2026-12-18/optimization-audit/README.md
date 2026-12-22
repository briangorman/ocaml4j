# Optimization audit, 2026-12-18

Is each optimization worth its code? For each one, a compiler with only that optimization
switched off (`switches.patch`: `OCAMLJC_OFF=name`) built a standard library and served as the
base for `compare.py --only suite,awfy --vms hotspot --forks 3 --iters 40` (HotSpot C2, Temurin
25.0.5.1+2). The candidate was the normal compiler at 5f17811. Ratio = with the optimization /
without it, so below 1 means it helps. `audit.sh` ran it; `changed.sh` recompiled each benchmark
with both compilers at a fixed path and compared the classes, which lists the programs the
optimization changes at all.

Noise: bdd measures about 1% slower in nearly every run, including runs where nothing changed;
infer_floats changes no benchmark class and still showed Havlak 1.056 in round 2. A single program
"apart" by up to ~5% is not evidence on its own; a geometric mean within ±0.5% is noise.

| Optimization | Lines | Round 1 | Round 2 | Programs changed | Clear effects (both directions) |
|---|---:|---:|---:|---|---|
| mark_iterators | 62 | 0.947 | | all, 1917 std classes | 14 apart |
| hints (inlining hints) | | 0.946 | | all, 1867 std classes | 10 apart |
| loopify | 221 | 0.978 | | all, 2495 std classes | polylist 0.62, Havlak 0.83, boyer 0.92 |
| infer_ints | 346 | 0.976 | | all, 746 std classes | polylist 0.54, mapfunctor 0.78, bdd 0.96 |
| prove_fields | 42 | 0.987 | | objects, mapfunctor; 34 std | mapfunctor 0.78, hashtbl 0.94, printf 0.97 |
| raw_storage | 110 | 0.989 | | awfy; 6 std | Havlak 0.85, Towers 0.94, CD 0.95, Json 0.96 |
| unbox_closures | 144 | 0.997 | | all, 701 std | Havlak 0.93, Storage 0.97; NBody 1.03 |
| option_fields | 61 | 0.999 | | awfy; 1 std | Havlak 0.97 |
| option_return | 127 | 0.998 | | all, 602 std | parallelwordcount 0.84 |
| vector_opt | 68 | 0.996 | | awfy; 1 std | mapfunctor 0.84 (noisy base) |
| lift | 157 | 0.998 | | all, 2927 std | boyer 0.96; Queens 1.02 |
| ranges (simplify_locals) | 50 | 1.006 | 0.996 | 11 programs, 565 std | round 1 DeltaBlue 1.12, sieve 1.09 did not repeat; round 2 Json 0.955 |
| load_cse | 92 | 0.996 | 0.998 | awfy; 0 std | none reproduced (round 1 knucleotide 1.021, round 2 jsoncli 0.971) |
| option_opt | 70 | 1.005 | 0.998 | all, 280 std | none reproduced |
| infer_floats | 165 | 0.997 | 0.999 | none | changes no benchmark (written for polymorphic float folds; see ../float-folds) |

Round 1 ran while profiling builds shared the machine during option_opt and vector_opt.
