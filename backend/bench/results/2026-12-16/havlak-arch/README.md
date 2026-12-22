# Havlak after type propagation

**Prioritize Vector and Set storage.** A private OCaml 5.5.2 fork preserved enough information to specialize all 11 inlined vector reads. Changing just those reads left allocation and performance essentially unchanged. A second experiment replaced the generated representation and operations together. The vector and set changes alone saved about a third of elapsed time. Combining them with dictionary and record changes almost halved it.

The compiler result and the layout experiments answer different questions. The fork compiled the original OCaml source. The layout experiments are hand-written replacements for parts of generated Java at commit `b7b097e`. They estimate what a specialized backend could achieve in a closed program. They do **not** implement a general optimization or establish a speedup for the shipping compiler.

## Main comparison

Median ms per outer iteration with the range of three JVM process medians. Allocation is approximate MB per iteration on GraalVM. [Raw timings](measurements.csv)

| Build | GraalVM | HotSpot | MB |
|---|---:|---:|---:|
| Committed compiler, direct emitter (stock) | 51.15 (50.55–52.45) | 49.65 (48.77–50.51) | 223.5 |
| Fork, propagated reads (typed) | 52.55 (51.14–53.60) | 49.64 (49.61–49.74) | 223.5 |
| Unmodified generated Havlak via javac (j) | 50.82 (50.75–52.01) | 49.52 (48.27–49.70) | 223.5 |
| Vector and Set (v) | 35.12 (34.76–35.15) | 32.10 (32.05–32.46) | 167.7 |
| Dictionary (d) | 44.47 (43.70–46.15) | 43.48 (42.86–43.86) | 214.9 |
| Node and finder (r) | 48.66 (48.03–49.31) | 44.93 (44.90–46.38) | 210.0 |
| Combined (vdr) | 26.00 (25.67–26.32) | 24.24 (24.14–24.48) | 145.5 |

Compare the fork with stock and the hand edits with j. Against j, vectors and sets saved 31% and 35%, the dictionary 13% and 12%, and records 4% and 9% on GraalVM and HotSpot respectively. The changes interact.

## How close the experiments came to Scala

A second [paired comparison](extended.csv) used the same vdr variant as a control and measured Scala with the same allocation probe. Each group has three fresh processes per VM. The table reports median ms and the range of process medians.

| Build | GraalVM | HotSpot | MB on GraalVM |
|---|---:|---:|---:|
| Combined, boxed dictionary values (vdrb) | 26.80 (26.57–27.40) | 24.61 (24.28–24.87) | 151.7 |
| Combined, primitive dictionary values (vdr) | 25.86 (25.70–26.69) | 25.19 (24.49–25.57) | 145.5 |
| Also flatten sets and specialize loop records and identity checks (vdrx) | 23.53 (23.48–23.77) | 22.03 (21.79–22.20) | 124.2 |
| Scala 3 | 21.30 (21.05–21.71) | 21.26 (21.22–21.46) | 151.3 |

The fastest hand-edited build took **10.5% longer than Scala on GraalVM and 3.6% longer on HotSpot**. It eliminated the extra set wrapper by keeping its vector directly, used primitive fields in SimpleLoop and replaced identity helpers with reference comparisons for known nodes. It allocated less than Scala but still took longer. The boxed dictionary control saved less memory, yet primitive values alone had no consistent timing advantage across VMs. Prioritize simplifying lookup, equality and storage access before adding new primitive specializations.

## What the fork recovered

The [private patch](../../../havlak_arch/fork.patch) classifies the actual argument of Som.Vector.t and Som.Set.t in Translcore before translation erases the type. It uses the stock Typeopt classifier, carries the result in diagnostic scopes, retains inlining frames in Closure even without debug mode, and specializes checked generic array reads during substitution. At the Clambda boundary it logs [call and array frames](types.tsv). The generated Havlak class lost 11 calls to Rt.arrayGet and gained nine Rt.aget and two Rt.ageti calls. Those operations still use arrays behind runtime wrappers, and the separately compiled append, set and dictionary workers still follow their generic contracts.

For instance, [step_d](../../../awfy/ocaml/havlak.ml#L218) supplied an integer vector to Som.Vector.for_each. The copy inside find_set supplied a node vector. The original read in [Som](../../../awfy/ocaml/som.ml#L79) is the same in both. The integer set traversal in step E had three frames, which exposed the concrete element even through Set.for_each.

**A permanent fork is premature.** The [stock compiler-libs control](../../../havlak_arch/control.patch) indexed Typedtree function types by unambiguous application spans, then matched the outermost Clambda frame. It recovered [zero of 11 without debug frames](no-debug.tsv) and [11 of 11 with -g](control-g.tsv). Each row gives the function, outer source line, frame count and type. This demonstrates coverage for this benchmark alone. Neither text in debug scopes nor a matching source position proves that a mutable array has a particular physical layout.

A durable implementation would use typed binder identities and representation parameters. Propagate them through argument substitution, aliases, captures and cross-unit summaries. At joins require compatible layouts. Keep generic representations when calls escape, type abstraction prevents proof or external code may observe the original object. A private hook is worth pursuing if the stock route misses important sites after those checks.

## What Scala does

Inspection of [Scala Som](../../../awfy/scala/Som.scala) and [Havlak](../../../awfy/scala/Havlak.scala), checked with javap on the compiled classes, explains the priorities.

- **Vector and Set.** Scala Vector uses Object[] with two int cursors. Its append uses arraylength, Arrays.copyOf and aastore. The integer collections use boxed Integer. The v experiment uses a single reference array, no ArrayBlock, direct indexed loops and a resolved equality test. It also changes the allocation timing of empty capacity and leaves spare slots null. These are bundled gains. Type propagation alone cannot justify these transformations.
- **Dictionary.** Scala Entry has a primitive hash, generic key and value and a typed next pointer. IdEntry.matches uses reference comparison. Havlak stores boxed Integer values. The d experiment keeps the chain, resizing, hash mixing and identity semantics but uses a direct worker, primitive values and a fused successful lookup. Missing keys are asserted impossible for this workload. A general worker must preserve the Option.get exception and evaluation order. The key type alone does not identify the hash or equality function.
- **Record layout.** Scala has a typed parent pointer, nullable block and loop references, primitive DFS numbers, int[] for header and last, and UnionFindNode[] for nodes. The r experiment uses a concrete Node and Finder, removes temporary option wrappers from node fields and retains the existing compact byte encoding for the enum. Scala itself uses an enum reference array. A real compiler needs a range proof for narrow integer fields, and must preserve identity, mutation and generic access when replacing options or blocks.

## Implementation order

1. Start with Vector.append, at, growth and the inlined iterator as one unit. Track every alias of storage. Prove spare capacity is unobservable or retain the OCaml fill semantics. Keep the original path for float arrays and escaping arrays. Measure a version with checked long indices and initialized padding before changing the ABI.
2. Specialize the identity dictionary only where the functor argument and operations are proven. Resolve the basic block hash and key comparison first. Compare direct lookup with and without primitive values.
3. Build typed Node and Finder layouts for a closed graph. Prove the absence of observable wrappers and out-of-range writes. Keep an escape boundary for polymorphic operations, Obj, Java interop and Marshal.

## Method and limitations

[Build and reproduction](../../../havlak_arch/README.md). The OCaml benchmark and Scala source were untouched. Each timed JVM ran Havlak 100 times with 1,500 inner iterations, a 2 GB fixed heap and CPUs 0–5. Use the median of the last 50 timings per JVM. The second of three rounds runs in reverse order. GraalVM CE 25.0.2 and Temurin 25.0.5.1 used the same harness flags. Allocation uses EmitterProbe totals including warmup and startup. Some diagnostic builds ran on other cores. [Initial one-process diagnostic](trace.csv) includes the fork with metadata only.

Only M_Havlak is recompiled with javac in the layout experiments. The remaining application classes use the direct emitter. All layout variants and the propagated-read fork passed the benchmark's five verified input sizes on GraalVM. Both VMs verified the normal size on every timed iteration. The oracle checks node and loop counts, not arbitrary use of the internal data structures. The experimental patch is confined to a private build, relies on benchmark names, and can change debug metadata. Never use these assumptions for arbitrary programs.
