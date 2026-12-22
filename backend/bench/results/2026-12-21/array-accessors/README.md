# Merging rawGet/rawSet/rawLength into arrayGet/arraySet/arrayLength

The maintenance review asked to consolidate duplicated array paths. Rt.raw* (bare Object[] arrays
of typed records and polymorphic buffers) were arrayGet/arraySet/arrayLength with the bare array
tested first, falling back to them. Now there is one helper for each, which takes bare arrays too.

HotSpot C2 (Temurin 25.0.5.1), `backend/bench/run.py --iters 20 --only ...`, steady ms (median of
the last half), mean of two runs each:

| program | before | bare array first (rejected) | ArrayBlock first, bare second (committed) |
|---|---:|---:|---:|
| sorting | 189.6 | 195.6 | 187.1 |
| knucleotide | 206.7 | 213.7 | 211.2 |
| nucleic | 30.3 | 28.9 | 28.6 |
| hashtbl | 35.5 | 34.5 | 35.4 |

Havlak (the main user of bare arrays), `backend/bench/awfy/run.py --jvms hotspot --langs ocaml
--only Havlak --forks 3`: 35.26 ms before, 35.22 ms after.

The full suite before and with the rejected order (12 iterations, one run) is in suite-before.txt
and suite-after.txt; sorting's 14% there was mostly noise, 3% on repetition.
