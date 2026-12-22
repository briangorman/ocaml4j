# Arrays and temporary data, December 16

[Built](#built) · [Pointer arrays](#arrays-that-start-as-integers) · [Storage](#storage) · [Havlak](#havlak) · [scala-kmeans](#scala-kmeans) · [Method](#method)

**Outcome.** Two compiler changes make unchanged scala-kmeans 13% faster on GraalVM and 39% on HotSpot, Havlak 12% and 16%, and hashtbl 7% on GraalVM. The sections after [Built](#built) are the bounds measured first, by editing generated Java.

## Built

1. **Pointer arrays.** `Array.make n c`, where the elements are of a variant type with constant and other constructors (lists, options, hash buckets), calls `Rt.makePointers`. From 16 elements it starts as `Object[]`. Below that it stays `long[]`. Type variables and abstract types are left alone, as they can be integers. The types come from the typed-tree scan that finds `bool array`.
2. **`let rec` records.** A typed record is made once, as its class, and its fields are then set. It used to be a generic block that a second record was copied into. When an integer field's value is not proven to be an integer there, the old code stays.

Medians of forks in ms, with ranges. Baseline `a154f24`.

| Workload | VM | Before | After | Change |
|---|---|---:|---:|---:|
| scala-kmeans | GraalVM | 172.2 (160.2–179.0) | 150.1 (143.1–155.9) | −13% |
| scala-kmeans | HotSpot | 229.5 (224.5–235.1) | 140.7 (137.0–146.2) | −39% |
| Havlak | GraalVM | 61.3 (60.1–68.6) | 54.0 (54.0–55.0) | −12% |
| Havlak | HotSpot | 62.6 (62.5–62.7) | 52.7 (52.4–53.1) | −16% |
| hashtbl | GraalVM | 35.3 (35.2–35.5) | 32.7 (32.6–32.8) | −7% |
| hashtbl | HotSpot | 43.9 (35.4–43.9) | 38.2 (33.6–39.8) | unclear, ranges overlap |
| Storage | GraalVM | 32.4 (32.3–33.3) | 31.2 (31.2–32.1) | −4% |
| Storage | HotSpot | 41.2 (40.3–41.4) | 39.8 (39.4–40.2) | −4% |

The geometric mean over the suite and AWFY is 0.991 on GraalVM and 0.990 on HotSpot. Slowdowns on HotSpot whose ranges did not overlap: Towers 8%, intlist 6% and Bounce 1%. The bytecode of intlist and Bounce is the same in both builds. Towers differs in one three-element array, stored as before, and its baseline forks also range from 23.5 to 25.5 ms.

The first version of `makePointers` passed short arrays on to the general `makeVect`, and Storage lost 7% on HotSpot. It now makes them itself. Raw data: [suite.csv](suite.csv) (3 forks of 60 iterations), [kmeans.csv](kmeans.csv) (5 forks of 30, standalone).

## Arrays that start as integers

`Array.make n []`, `None` or `Empty` passes an immediate value, so the array starts as `long[]` and is converted at the first store of a block. Counts show that conversions are rare. The cost is in the code around the array: making the conversion itself faster changed nothing.

Medians of forks in ms, with ranges.

| Workload | VM | Baseline | Pointers from 16 elements | Change |
|---|---|---:|---:|---:|
| scala-kmeans | GraalVM | 167.2 (165.9–172.6) | 144.9 (142.9–146.4) | −13% |
| scala-kmeans | HotSpot | 229.3 (228.1–234.4) | 141.5 (139.1–144.3) | −38% |
| Havlak | GraalVM | 61.5 (60.5–62.2) | 55.8 (55.2–58.3) | −9% |
| Havlak | HotSpot | 63.4 (62.4–63.5) | 59.4 (58.7–59.6) | −6% |
| hashtbl | GraalVM | 35.4 (35.2–35.8) | 32.7 (32.7–32.8) | −7% |
| hashtbl | HotSpot | 42.2 (36.8–44.5) | 37.5 (37.3–41.7) | unclear, ranges overlap |
| knucleotide | both | 214.6, 215.5 | 212.0, 211.2 | none, ranges overlap |
| Storage | both | 32.7, 40.4 | 32.2, 39.8 | −1%, ranges overlap on GraalVM |

**The threshold matters.** Storage's leaves are 1 to 10 constants that are never overwritten. Making them pointers at any size costs 38% on GraalVM and 28% on HotSpot, although it allocates 15% less: filling an `Object[]` runs a GC barrier per element, and a new `long[]` is already zero. 16 is the only threshold tried.

## Storage

Exact counts per iteration: 5.46 million arrays, 5.46 million `ArrayBlock`s, 5.46 million `Node` blocks, no conversions and no options. Java makes the same arrays without the two wrappers.

| Variant | GraalVM | HotSpot | MB |
|---|---:|---:|---:|
| As generated | 32.2 | 40.8 | 551 |
| No `ArrayBlock` or `Node`, leaves filled | 33.8 | 34.8 | 207 |
| And leaves left null, as in Java | 17.2 | 21.2 | 207 |
| Java | 15.5–22.7 | 15.4 | 214–233 |

No practical change came out of this. The wrappers carry the tag and the storage kind, and null cannot stand for a constant without a check on every read. Building small arrays as literals to avoid barriers made the program 63% slower on GraalVM.

## Havlak

Per iteration: 0.28 million `let rec` records, 1.74 million vectors, one-field blocks, nearly all options, at 1.67 million on GraalVM and 0.83 million on HotSpot, 0.69 million arrays, 2,000 conversions. Java allocates about half the bytes for the same objects.

| Hand edit | GraalVM | HotSpot |
|---|---:|---:|
| Dictionary buckets start as pointers | 0.90 | 0.94 |
| `let rec node = { ... }` allocated once, as its typed class | 0.95 | 0.87 |
| Both | 0.89 | 0.85 |
| Vector padding left null | 0.94 | 0.93 |
| Dictionary lookup without its option | 0.96 | 0.99 |
| Functor's hash and equality inlined | 0.95 | 0.98 |
| Closed closure allocated once | 0.99 | 0.99 |
| Cross-unit calls with unboxed integers | 0.99 | 0.99 |
| Everything | 0.78 | 0.74 |
| Java | 0.35 | 0.34 |

The `let rec` record is built twice in the baseline: a generic dummy block and the typed record copied into it. The dummy stays, so every later typed access takes the slow path. GC pauses are under 2% of the time. With everything applied Havlak still takes over twice Java's time, and the profile has no dominant method.

## scala-kmeans

Three steps per run; ms per run.

| Variant | GraalVM | HotSpot |
|---|---:|---:|
| Unchanged port (lists) | 171.9 | 231.8 |
| Same algorithm, growable array per group | 106.1 | 89.7 |
| Running sums, no groups (different algorithm) | 79.6 | 74.2 |
| Java port | 112.3 | 102.7 |

* **Summation** takes about 25 ms a step from lists and 2.5 ms from arrays. The loop is already unboxed. The likely cause is dependent cache misses, as each group's cells are scattered among the others'. That is the list's cost, not the compiler's.
* **Grouping** took 52 ms a step on HotSpot from lists and 27 from arrays. With `groups` starting as pointers it takes 23 from lists.

## Method

Generated Java edited by hand, compiled with javac and placed ahead of the original classes. Three to seven alternating forks, 60 iterations for AWFY, 40 for hashtbl and knucleotide, 30 for k-means, median of the second half, 2 GiB heap, G1, CPUs 0–5. Allocation is the thread's exact byte count. Object counts come from class histograms around one warm iteration and from counters in a patched runtime. K-means ran outside Renaissance with the same points, and the variants' centres agree to the two decimals printed. Baseline `a154f24`.

The hand-edited variants are not kept, nor are their per-fork times.
