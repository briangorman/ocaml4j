# Compact enumeration and char arrays (byte[] storage): measured, removed

The maintenance review asked whether byte[] storage for arrays of chars and of enumerations
(Rt.makeOctets/getOctet/setOctet, and a byte[] case in every ArrayBlock and ArrayPrims path)
justified its code.

- **Users:** none of the 27 benchmark programs (backend/bench/programs, tests/bench/suite/programs)
  emits it; neither do the compiled stdlib nor the examples. Of every unit in the project tool's
  cache, one used it. Havlak is the one benchmark that does.
- **Allocation:** 0.7% of Havlak's (2026-12-16/havlak).
- **Time:** Havlak on HotSpot C2 (Temurin 25), `backend/bench/awfy/run.py --jvms hotspot --langs ocaml
  --only Havlak --forks 3`, median of the second half of 100 iterations per fork:

| | fork 1 | fork 2 | fork 3 | summary |
|---|---:|---:|---:|---:|
| with byte[] storage | 35.70 | 35.18 | 35.00 | 35.18 ms |
| without | 35.56 | 35.26 | 34.77 | 35.26 ms |

No measurable difference. Removed; tests/ocaml/basic/octet_array.ml stays as a behaviour test.
