# Phase 1 code review and measurements, December 16

[Build results](#builds) · [Runtime results](#generated-code) · [Verification](#verification)

**What changed since `53f508b`** — The build tool skips redundant filesystem work, the bootstrap script compiles compatible units together, and the JVM backend preserves enough type information to store boolean arrays compactly. The OCaml compiler sources, public OCaml array API and default JVM flags are unchanged.

## Code walkthrough

### 1. Skip repeated work on incremental builds

- [Compiled.java — toolchainKey](../../../../../tool/src/main/java/org/ocaml4j/tool/Compiled.java#L299) previously walked thousands of library files even on a cache hit. It now reuses the SHA-256 generation name under `jstd.generations` when it matches `classes/.done`. Mutable layouts still use the file scan.
- [Compiled.java — cmtIndex](../../../../../tool/src/main/java/org/ocaml4j/tool/Compiled.java#L153) indexes only linked units outside the standard library. If every unit has a preferred local typed tree, lookup ends before searching installed packages. Otherwise the existing search order and duplicate scoring still apply.
- [ocamljc.ml — compiled](../../../../ocamljc.ml#L4623) defers rereading typed trees for launcher roots until `-main` requests them.

**Review focus.** The digest shortcut trusts published generations to remain immutable. Editing a published class in place without changing its marker can leave the cache stale. The [incremental test](../../../../incremental-test.sh) now covers a Dune-style local executable and a dependency moved to a sibling library.

### 2. Start the self-hosted compiler fewer times

[stdlib.sh](../../../../stdlib.sh#L71) previously started a compiler for each interface attempt and implementation. It now sends adjacent files with the same working directory and compiler options to one process. Each file keeps its own output prefix and relative source path. Interface compilation follows OCaml 5.5.2 dependency groups while the final link order stays the same.

**Review focus.** The interface schedule depends on the OCaml release. If a batch fails, the script retries interfaces individually until they succeed or a pass makes no progress. Compare interface checksums and link order when reviewing this change. Generated symbol numbers can vary between per-file and batched builds.

### 3. Preserve boolean array types through lowering

Consider this OCaml code.

```ocaml
let flags = Array.make 5000 true
let () = flags.(2) <- false
let marked = flags.(2)
```

OCaml lowering groups booleans and integers under `Pintarray`. Previously both used eight-byte elements. Phase 1 changes three points on the path from source to the JVM.

1. [ocamljc.ml](../../../../ocamljc.ml#L449) records boolean array types at unambiguous application locations in the typed tree. During [emission](../../../../ocamljc.ml#L2387), matching operations can call `Rt.makeFlags`, `Rt.setFlag` and `Rt.getFlag`. This works for source and precompiled `.cmt` input.
2. [Rt.java](../../../../../core/src/main/java/org/ocaml4j/core/compiled/Rt.java#L853) checks the actual storage. Recognized allocations can use `boolean[]`. Accessors also accept ordinary arrays, including values returned by generic code or Marshal.
3. [ArrayBlock.java](../../../../../core/src/main/java/org/ocaml4j/core/ArrayBlock.java) keeps the same wrapper so aliases observe mutations. Generic reads expose OCaml values 0 and 1. An incompatible write converts storage to `Object[]` inside the wrapper. [ArrayPrims.java](../../../../../core/src/main/java/org/ocaml4j/core/prims/ArrayPrims.java#L138) handles slicing, concatenation, overlapping blits and fills across storage types.

**Review focus.** Source locations are hints. Duplicate application locations lose specialization, and literals or erased types may still use ordinary storage. Newly emitted helper calls require the matching core runtime. [Compiler tests](../../../../compiler-test.sh) inspect generated calls for both input paths. [Java tests](../../../../../core/src/test/java/org/ocaml4j/core/FlagArrayTest.java) exercise storage and widening. The [OCaml differential case](../../../../../tests/ocaml/basic/flag_array.ml) checks aliases, bulk operations, Marshal, hashing, comparison and bounds errors.

### 4. Keep the measurements comparable

[LayoutProbe.java](../../../LayoutProbe.java) now measures the wrapper and boolean payload together. [phases.py](../../../phases.py) tracks launcher generation after root collection moved. [sieve_layout.py](../../../sieve_layout.py) recognizes both versions of the emitted helpers. The compact-header comparison below was an experiment only.

## Measurement scope

The candidate includes the compiler, core runtime, standard library and build tool changes together. Both use stock OCaml 5.5.2. Other validation jobs shared the host. Treat small timing changes as provisional.

## Builds

[Three runs per version](builds.csv) of the four-unit incremental test, measured inside the build tool. These were unpinned runs grouped by version. The original survey's 147 ms no-op was a separate observation.

| Case | Baseline median, ms | Phase 1 median, ms |
|---|---:|---:|
| Empty cache | 346.2 | 188.4 |
| No changes | 123.8 | 69.8 |
| Leaf edit | 166.9 | 120.1 |
| Dependency edit | 172.0 | 136.1 |
| Add module | 174.4 | 141.4 |
| Clean reference | 335.2 | 171.3 |

The stage 2 standard library took **54 seconds** (43–97 s in the fixpoint run), down from 309 s in the survey. A separate run with the previous stage 2 compiler and the new script took 58.4 s. These are single observations. The script groups adjacent units with compatible options and retries interfaces individually if the dependency schedule fails. Injecting a batch failure and a single interface failure produced the same classes after retry.

Per-file and batched builds agreed on interface files and link order. Compiler-generated symbol numbering changed some implementation artifacts. With batching, native and self-hosted builds agreed byte for byte on all 4,484 library classes. Stage 4 matched stage 3 at 190 s.

## Generated code

[Per-fork results](arrays.csv) for unchanged AWFY programs compiled by the native direct emitter. Times are medians of three fork medians with ranges in parentheses, in ms per outer iteration. The allocation column gives approximate decimal MB per iteration on either VM.

| Workload | VM | Baseline | Phase 1 | Time saved | Allocation before → after |
|---|---|---:|---:|---:|---:|
| Sieve | GraalVM | 29.96 (29.87–30.71) | 26.79 (26.25–27.93) | 10.6% | 120.3 → 15.2 |
| Sieve | HotSpot | 25.69 (24.53–26.08) | 21.99 (21.54–22.24) | 14.4% | 120.2 → 15.2 |
| Queens | GraalVM | 17.41 (17.35–17.43) | 16.57 (16.48–17.13) | 4.8% | 5.59 → 2.79 |
| Queens | HotSpot | 19.69 (19.54–19.88) | 18.93 (18.85–18.97) | 3.9% | 5.59 → 2.79 |

The [layout probe](layout.csv) measured 5,040 bytes including the wrapper for 5,000 flags, down from 40,040. Sieve makes 3,000 of these arrays per iteration, accounting for the 105 MB reduction. Queens allocation halved, but shorter exploratory runs with an intermediate build showed a small slowdown. Its throughput gain remains uncertain.

For reproduction, build each revision with its matching runtime and standard library. Use [EmitterProbe](../../../EmitterProbe.java) with the [AWFY runner](../../../awfy/run.py) JVM options (2 GB heap), CPU set 0–5, GraalVM CE 25.0.2 and Temurin 25.0.5.1. Run Sieve with 3,000 inner iterations and Queens with 1,000. Alternate baseline/candidate order in successive pairs of fresh JVMs. Use the final 50 of 100 timings for each median. Allocation and GC counters cover the full probe.

[Compact headers](headers.csv) used the candidate on GraalVM, toggling `-XX:±UseCompactObjectHeaders` in three alternating pairs with 40 iterations and the final 20 timed. Median times in ms went from 22.17 to 18.14 for polylist, 27.18 to 24.49 for Sieve, 26.11 to 31.63 for List and 16.06 to 20.37 for Queens. The default stays unchanged.

## Verification

From the repository root with the environment loaded and Maven artifacts packaged, run the following checks.

```sh
source env.sh
backend/incremental-test.sh
backend/compiler-test.sh
backend/emitter-test.sh
backend/difftest.sh
OCAMLJC_STAGE1=native backend/selfhost.sh --fixpoint "$(mktemp -d)"
mvn -o verify -Ptestsuite-jvm -pl tests -Dtest=OCamlTestsuiteTest
```

All 72 differential cases passed. Both emitters verified 4,484 classes. The upstream JVM suite had 416 passes, 28 expected failures and 248 skips among applicable tests. All 14 AWFY workloads completed 12 iterations on each VM as a correctness check. Only Sieve and Queens received the longer paired runtime comparison.
