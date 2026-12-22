# Havlak allocation and elapsed time

The baseline is 7b00afe. It already includes the [pointer arrays and recursive record changes](../arrays/README.md). Both builds compile the same [Havlak](../../../awfy/ocaml/havlak.ml) and [Som](../../../awfy/ocaml/som.ml) sources using the direct emitter and stock OCaml 5.5.2.

## What changed

- In `find_set`, the compiler delays construction of the empty path buffer until the first append. Before then its fields read as their initial constants. Subsequent calls and reads use the same object, even after a call mutates the buffer and raises. The compiler leaves the allocation in place if it cannot account for every use.
- In the work loop, inlining exposes `Vector.remove_first`. The compiler combines construction of an option and its immediate match, preserving the index update and evaluating the payload once. It leaves wrappers that escape, including dictionary lookup results across calls.
- The seven values in `basic_block_class` fit in unsigned bytes. Typed accesses check the backing storage and fall back for arrays created through generic code. The compiler also recognizes characters and other constant variants with at most 256 constructors.
- Short polymorphic buffers of up to 32 elements reuse boxed elements in an object array. On these JVMs compressed references occupy four bytes versus eight per long, and generic reads can reuse an existing box. This benefits integer predecessor vectors. The threshold is a heuristic. Large buffers retain the existing representation and float arrays stay flat. The compiler keeps full-width integers for `header` and `last` because the declarations allow values outside the 32-bit range.

## Measurements

The [paired comparison](paired.csv) used each compiler’s own standard library and runtime after the test jobs finished. Times are in milliseconds per iteration, with the range of the three process medians in parentheses.

| VM | Baseline | Optimized | Time saved | MB per iteration |
|---|---:|---:|---:|---:|
| GraalVM | 55.22 (54.89–55.33) | 51.09 (50.89–51.13) | 7.5% | 277.7 → 223.5 |
| HotSpot | 53.41 (53.39–53.86) | 49.06 (49.02–49.24) | 8.1% | 277.6 → 223.5 |

The [shared standard library comparison](shared-stdlib.csv) held the baseline standard library fixed to isolate changes to the application and runtime. Median elapsed time fell from 55.72 to 52.67 ms on GraalVM and from 53.14 to 49.81 ms on HotSpot. Allocation fell by about 54 MB per iteration on both VMs.

[Individual experiments](individual.csv) used one process per VM and configuration, 60 iterations each. Allocation estimates are stable enough to show where the savings came from. Treat individual timings as exploratory.

| Configuration | CSV label | GraalVM MB/iteration | HotSpot MB/iteration |
|---|---|---:|---:|
| Baseline | base | 277.90 | 277.68 |
| Delay empty buffers | v | 257.60 | 257.44 |
| Fuse immediate option matches | o | 271.16 | 270.99 |
| Compact enumerations and characters | c | 275.90 | 275.72 |
| All three | ovc | 248.90 | 248.77 |
| Also use short polymorphic reference buffers | opt | 223.75 | 223.57 |

## Method

Use the [AWFY runner](../../../awfy/run.py) unit order and JVM flags. Compile [EmitterProbe](../../../EmitterProbe.java) with JDK 25 and launch it in place of Main with arguments `Havlak 100 1500`. The probe invokes Main and reports total JVM thread allocations and GC milliseconds at shutdown. Divide allocated bytes by the full iteration count. This includes startup and warmup. The harness checks the loop and node counts every iteration.

The paired comparisons used GraalVM CE 25.0.2 and Temurin 25.0.5.1, CPUs 0–5, a fixed 2 GB heap, three fresh processes per configuration and VM, and reversed order for the middle pair. Each CSV row contains a whole process. Compute the median of the final 50 iteration times in microseconds, then the median and range of those three process medians. The comparison is local to this machine. The earlier shared-library and individual runs overlapped some build or test activity. An [earlier full rebuild run](concurrent.csv) overlapped the upstream suite and showed large timing swings. It is excluded from the primary comparison.


## Functional checks

All five verified Havlak sizes (1, 15, 150, 1500 and 15000) passed with full JVM verification on both VMs. All 14 AWFY ports passed a GraalVM correctness run at their normal sizes. These checks cover outputs, not the performance of other workloads.

The final differential run passed 78 cases against native OCaml or bytecode. Compiler integration, core unit tests and emitter verification passed, including 4,484 standard-library classes. The upstream JVM suite recorded 416 passes, 28 expected failures and 248 skips among applicable cases, with no new failures.
