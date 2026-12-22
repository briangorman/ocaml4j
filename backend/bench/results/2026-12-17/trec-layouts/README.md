# Typed record layouts written by the compiler

Task 2. Base `957c9cb`, with the [nested import fix](../nested-imports/README.md) and core's 541 pre-generated TRec classes. The candidate generates layouts with `backend/trec_layout.ml`. GraalVM CE 25.0.2+10.1 and Temurin 25.0.5.1+2. One quiet machine, run serially.

**Decision: merge.** Core is 70% smaller. The few layout classes a program uses move into its output, at 1.5–2.5 KB compressed each. Combined deployed bytes fall by 1.43 MB for AWFY with its standard library. Throughput and allocation are unchanged.

## What changed

- `trec_layout.ml` names the layouts, maps fields to members and writes each class as Java text. The direct emitter or javac compiles it, so both emitters use one definition. Layout choices are unchanged.
- Each output that allocates or reads a layout contains its class, once: `TRec1_R<n>_<mask>` for 2–8 fields, `TRec1_L<p>_<l>` for 9–12. Classes are in the unnamed package, like the units' classes. Copies from separately compiled libraries are identical, so whichever comes first on the class path or in an uberjar serves all.
- The `1` is the version of the definitions. Change it with any change to their members or to the `TRec` contract. Classes of different versions coexist. Each reads records of the other through the generic fallback, as it reads records made by Marshal or Obj.
- Core keeps the abstract `TRec`, now non-sealed with protected hooks, and the integer list cell `TRec.R2_1`, which the runtime's helpers test for. `scripts/gen-trec.py` and the 38,545-line `TRec.java` are gone. `TRec.large` became a static `of` on each large class.

**Older compiled artifacts.** Classes compiled before this change name `org.ocaml4j.core.TRec$R<n>_<m>`, which the new runtime lacks. The project tool's cache keys include the compiler and runtime, so it recompiles them. A stale plugin fails to load with a message saying so. Another stale class fails with `NoClassDefFoundError` naming the missing class. Compile it again. Uberjars carry their own runtime and are unaffected.

## Tests

- `tests/ocaml/basic/trec_layouts.ml` (differential) covers small masks, large records with ints in different positions, twelve and thirteen fields, bare options, bare arrays, integer lists, aliases, abstract readers, Obj-built records, Marshal round trips, equality, comparison and hashing.
- `backend/TRecCheck.java` runs core's former layout unit tests against the generated classes under both emitters with `-Xverify:all`.
- `classdiff.py` shows the two emitters' layout classes identical in 273 of 275 methods. Two `setSlot` methods differ by one local slot.
- `backend/compiler-test.sh` checks the following cases:
  - core ships no layouts,
  - each layout class is written once per output,
  - two separately compiled libraries and a reader-only unit write identical copies,
  - a rebuild is byte-identical,
  - the program runs from class directories or from jars in another order.
- `backend/dynlink-test.sh` has one plugin make the program's record and another carry a layout only it uses.

Release checks: compiler integration and differential tests (84/84) passed on both VMs. The emitter, incremental, dynlink and harness tests passed, as did the self-hosting stage 3/4 fixpoint, the upstream suite with no new failures and `mvn verify` (98 tests).

## Size and startup

[sizes.csv](sizes.csv), from [measure_sizes.sh](measure_sizes.sh). Jar sizes are `jar cf` of the class directory. Startup is the median of 11 fresh JVMs for a program that makes one typed record, with the standard library. It uses no class data sharing archive of the program.

| | Base | Candidate | Change |
|---|---:|---:|---:|
| Core jar | 2,110,406 B | 630,052 B | −1,480,354 B |
| Core classes | 711 | 173 | −538 |
| Primitive table | 1,096,028 B | 157,773 B | −86% |
| Standard library jar | 3,763,994 B | 3,786,841 B | +22,847 B (12 layouts) |
| AWFY jar | 412,738 B | 443,286 B | +30,548 B (15 layouts) |
| Bench suite, 26 programs, class bytes | 1,199,294 B | 1,223,962 B | +24,668 B (6 layouts) |
| Core + standard library + AWFY | 6,287,138 B | 4,860,179 B | −1,426,959 B |
| Clean standard library build | 3.52 s | 3.45 s | |
| AWFY compile | 0.32 s | 0.33 s | |
| Startup, GraalVM | 230 ms | 218 ms | |
| Startup, HotSpot | 207 ms | 193 ms | |
| Classes loaded (GraalVM / HotSpot) | 2,603 / 2,546 | 2,565 / 2,508 | −38 |

## Throughput

`compare.py --forks 3`, 40 iterations for the suite and 100 for AWFY: [suite.txt](suite.txt), [awfy.txt](awfy.txt), per-fork data in the CSV files.

| | GraalVM | HotSpot |
|---|---:|---:|
| Suite geometric mean | 0.990 | 0.996 |
| AWFY geometric mean | 0.989 | 1.005 |

The [nested import run](../nested-imports/README.md#suite-and-awfy) compared identical code. Its spread, up to 4% with separated ranges, bounds the noise. All individual differences here stay within that bound except two, whose base runs had outlying forks: sieve on GraalVM (0.83, base range 46–56 ms) and DeltaBlue on GraalVM (0.87, ranges overlap). Allocation per iteration is unchanged within noise.

```bash
python3 backend/bench/compare.py --save "$out/base-t1"     # at 957c9cb
python3 backend/bench/compare.py --base "$out/base-t1" --only suite --forks 3 --iters 40 --csv suite.csv
python3 backend/bench/compare.py --base "$out/base-t1" --only awfy --forks 3 --iters 100 --csv awfy.csv
backend/bench/results/2026-12-17/trec-layouts/measure_sizes.sh "$PWD" "$JSTD" LABEL
```
