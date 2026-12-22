# Generic data: integers in list cells, December 16

[What changed](#what-changed) · [Results](#results) · [Hashtbl](#hashtbl) · [Verification](#verification)

**Outcome.** Polylist, unchanged, takes 29% less time on GraalVM and 45% less on HotSpot. Nothing else measured changed beyond noise, apart from a possible 4–5% on a new integer-list program. The Hashtbl half of this experiment stops at hand-written bounds.

The decision test asked for a gain in hashtbl or polylist and in a second, existing workload such as knucleotide. **The second part is not met.** Knucleotide did not change, and intlist was written for this work.

## Bounds first

Before changing the compiler, the generated Java of both programs was edited by hand. Medians of five alternating forks, in ms.

| Variant | GraalVM | HotSpot |
|---|---:|---:|
| polylist as generated | 21.1 | 29.8 |
| List.map's cells hold their ints, readers unchanged | 20.4 | 31.6 |
| filter's too, readers unchanged | 23.3 | 32.1 |
| Every cell and every reader typed | **15.2** | **17.2** |
| hashtbl as generated | 35.8–36.1 | 36.4–38.4 |
| `find`, `replace` and `remove` with an integer key argument | 35.1 | 35.1 |
| And key and data stored as ints in the bucket cells | 32.7–32.9 | 34.6–35.1 |
| And `find` returning an int | **30.4** | **30.8** |

A specialised cell pays only if its readers are specialised too. Otherwise each read allocates the box again.

## What changed

All in [ocamljc.ml](../../../../ocamljc.ml), between closure conversion and emission, with stock OCaml. No flags.

1. **Integer inference (`infer_ints`).** Code inlined from a polymorphic function keeps generic value kinds. The pass marks locals, handler variables, parameters and results as integers when every value they receive is one, or when the code uses them as one before any call, branch or raise. A use after a test proves nothing: a GADT match or `Obj.is_int` may guard it.
2. **Where lists go (`analyse_flow`).** Variables and results that can hold the same cells form one class. A class that reaches an unknown function, another unit, a closure, a block, an exported function's result or a boxed read of an element keeps ordinary cells.
3. **Cells.** In the remaining classes, a cell with a computed integer head is the existing `TRec.R2_1` class: 32 bytes instead of 56. Readers test for it and fall back to the general helpers, so a cell of either kind is valid anywhere.
4. **Results in tail position.** When one arm of a branch is an integer and another is a call that raises (`Hashtbl`'s `key_index`), the integer is no longer boxed to join them.

**Without step 2 this would have been a regression.** The first version specialised every integer cell. A list built with `List.map` and passed to `List.sort` and `List.mem` took 13% longer on GraalVM and 26% on HotSpot. [mixedlist.ml](../../../programs/mixedlist.ml) keeps that case.

**Limits.** A list returned by an exported function keeps its boxes, so a program without an `.mli` benefits less. Only integers are handled, and only cells of two fields.

## Results

Baseline `d9c812a` against this change, each with its own compiler, runtime and standard library. Medians of the forks' medians with ranges, in ms. Allocation is approximate, from the GC log.

| Workload | VM | Baseline | New | Change | MB per iteration |
|---|---|---:|---:|---:|---:|
| polylist | GraalVM | 20.97 (20.85–20.99) | 14.79 (14.73–14.82) | −29% | 184 → 125 |
| polylist | HotSpot | 29.67 (29.66–29.94) | 16.18 (15.95–16.22) | −45% | 211 → 119 |
| intlist, 10 forks | GraalVM | 4.55 (4.46–4.69) | 4.39 (4.33–4.54) | −4%, ranges overlap | 42 → 42 |
| intlist, 10 forks | HotSpot | 5.42 (5.34–5.69) | 5.16 (4.97–6.08) | −5%, ranges overlap | 39 → 39 |
| mixedlist | GraalVM | 12.62 (12.57–12.65) | 12.58 (12.56–12.67) | none | 123 → 126 |
| mixedlist | HotSpot | 15.34 (15.28–15.39) | 15.18 (15.15–15.20) | −1% | 121 → 119 |
| knucleotide | GraalVM | 214.6 (203.3–217.9) | 211.6 (209.6–213.9) | none | 297 → 296 |
| knucleotide | HotSpot | 209.9 (208.2–213.3) | 214.8 (212.9–216.8) | none, ranges overlap | 297 → 299 |
| hashtbl | GraalVM | 35.24 (35.01–36.27) | 35.06 (34.86–35.24) | none | |
| hashtbl | HotSpot | 36.26 (35.56–44.28) | 36.12 (35.97–43.41) | none | |

* **All 26 programs of the suite** ([suite.csv](suite.csv), 3 forks, 40 iterations): geometric mean 0.994 on GraalVM and 0.977 on HotSpot. Polylist accounts for both.
* **AWFY** ([awfy.csv](awfy.csv), 3 forks, 100 iterations): 0.999 and 1.009. The 1.009 comes from DeltaBlue, whose forks fall at about 9.6 or 11.5 ms with either build.
* **Apparent regressions.** bdd (+3% on GraalVM), jsoncli (+6% on HotSpot) and DeltaBlue (+18% on HotSpot) looked slower. With [10 forks](repeat.csv) all are within 1%. taku (+6% on GraalVM) and objects compile to identical code.
* **Compiler cost.** From typed trees, five large compiler-libs units took about 0–6% more CPU time. Their classes are 0.1–0.4% smaller, the standard library's 0.2% larger.

```sh
git worktree add /tmp/base d9c812a      # build it, and there: save its compiler, runtime and stdlib
backend/bench/compare.py --save /tmp/baseline     # (copy compare.py over; d9c812a lacks it)
backend/bench/compare.py --base /tmp/baseline --only suite --forks 3 --iters 40 --csv suite.csv
```

## Hashtbl

A worker that takes the key unboxed saves 3–4%: probing the table costs more than allocating the key. The 15–20% needs the key and data in the bucket cell. The flow analysis cannot show that this is safe, because the table's functions are in another unit and a bucket's data can be assigned later. `'b option` data starts as the integer `None` and can become a block, and a functor's `equal` can identify an integer key with a block. It needs the table's type at the call site, from the typed tree, and a cell that can fall back to boxed contents as `LongRef` does.

## Verification

* [int_cells.ml](../../../../../tests/ocaml/basic/int_cells.ml) compares with native OCaml: generic equality, hashing, sorting, Marshal and its sharing, `Obj`, weak pointers, 63-bit wrapping, GADT branches, exceptions and effects while a list is built.
* [compiler-test.sh](../../../../compiler-test.sh) checks in the generated code which lists are specialised and which are not.
* Passed: differential tests (73 compiled, 73 interpreted), emitter comparison and class verification, incremental builds, the upstream OCaml testsuite on compiled code, `mvn verify`, and the self-hosting fixpoint.
