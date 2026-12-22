# Where OCaml values cost space on the JVM

See the [JVM size measurements](bench/results/2026-12-16/layout.csv) for the object counts behind this comparison.

**Boxing an integer can make a list cell more than twice its native size.** Native OCaml stores the integer in the field itself. A JVM reference field needs a reference to a `Long`. That box may be cached, shared or eliminated by the JIT. A distinct escaping box costs 24 bytes in this run. Arrays have a different problem. Native OCaml and unspecialized JVM arrays spend eight bytes per boolean flag. Recognized boolean `Array.make` sites now use a denser `boolean[]`.

## Comparing equivalent payloads

The native column counts 64-bit OCaml 5.5.2 heap words, including the block header, assuming flat float arrays. JVM counts are specific to the measured VM settings. Both columns exclude allocator fragmentation, class metadata and previously allocated objects reached by reference. Count a shared tail or a reused box once across the entire graph. These are materialized sizes, independent of how often the program allocates them.

| Value | Native bytes | JVM bytes | JVM representation |
|---|---:|---:|---|
| `Some x`, existing reference | 16 | 24 | `Block1` |
| Integer list cell, shared box | 24 | 32 | `Block2` |
| Integer list cell, new box | 24 | 56 | `Block2` and `Long` |
| Integer list cell, list read as integers in its unit | 24 | 32 | `TRec.R2_1` |
| Mutable record, one integer and one reference | 24 | 32 | `TRec.R2_1` |
| Mutable record, two integers | 24 | 40 | `TRec1_R2_3`, written by the compiler |
| Integer reference cell | 16 | 32 | `LongRef` |
| Three-float record at a recognized site | 32 | 40 | `FRec3` |
| Three-element float array | 32 | 56 | `FloatBlock` and `double[3]` |
| 16-byte string | 32 | 48 | `MlString` and `byte[16]` |
| Array of four references | 40 | 56 | `ArrayBlock` and `Object[4]` |
| Array of four references, in a record's `'a array` field | 40 | 32 | `Object[4]`, until read as a value ([raw_storage.ml](raw_storage.ml)) |
| Array of four integers | 40 | 72 | `ArrayBlock` and `long[4]` |
| 5,000 booleans, specialized | 40,008 | 5,040 | [Measured wrapper and boolean array](bench/results/2026-12-16/phase1/layout.csv) |
| 5,000 booleans, unspecialized | 40,008 | 40,040 | `ArrayBlock` and `long[5000]` |

Two consequences matter when choosing experiments.

* **Specialization can increase shallow size.** Two inline longs cost 40 bytes versus 32 for two reference slots. They pay off when the program avoids boxes or loads through pointers. For a million list cells with fresh integer boxes, the model gives 56 MB versus 24 MB native. A `TRec.R2_1` cell saves 24 MB. The compiler uses it when a [flow analysis](bench/results/2026-12-16/generic/README.md) shows that nothing reads the list's elements boxed. A list of cached small integers has no such box savings.
* **Wrapper cost depends on array length.** Four integers cost 80% more than native. For 5,000 unspecialized flags the extra 32 bytes are under 0.1%. A bare Java `boolean[5000]` measured 5,016 bytes. Keeping a 24-byte wrapper around that array saves 35,000 bytes per allocation. At 3,000 inner iterations of [Sieve](bench/awfy/ocaml/sieve.ml), the measured reduction is 105 MB per outer iteration. The [Phase 1 measurements](bench/results/2026-12-16/phase1/README.md) confirm the isolated experiment. Peak memory depends on object lifetimes.

## Follow the representation through the compiler

The native source references below are relative to `toolchain/target/build/ocaml-5.5.2/` after bootstrap. The equivalent JVM implementation is in [ocamljc.ml](ocamljc.ml) and [core](../core/src/main/java/org/ocaml4j/core/).

1. **Immediate values.** In `runtime/caml/mlvalues.h`, `Val_long` shifts the signed 63-bit payload and sets the low bit. Generic native code can copy this word or a block pointer without allocating. On the JVM, [Values.wrap](../core/src/main/java/org/ocaml4j/core/Values.java) restores the 63-bit range. The compiler's `sig_of_kinds` selects primitive `long` and `double` arguments and results for eligible methods. The generic calling convention uses `Object`. A JVM `long[]` cannot safely hide arbitrary managed references from the collector. OCaml `int64` is a separate case, already boxed in native generic code by `runtime/ints.c` → `caml_copy_int64`.
2. **Blocks.** Native `Hd_val` reads one word immediately before the fields, encoding size, tag and GC metadata. In `asmcomp/cmmgen.ml`, `Pmakeblock` lowers to `make_alloc`. JVM [Block](../core/src/main/java/org/ocaml4j/core/Block.java) carries a mutable tag and an ephemeron sidecar reference. `Block1` through `Block8` hold fields directly, with an overflow array for larger blocks. The compiler's `typed_layout` selects [TRec](../core/src/main/java/org/ocaml4j/core/TRec.java) for eligible mutable records of two to eight fields with at least one immediate field. Other fields, including floats in mixed records, remain references. [LongRef](../core/src/main/java/org/ocaml4j/core/LongRef.java) retains a boxed fallback.
3. **Arrays and floats.** In `typing/typeopt.ml`, `array_type_kind` groups immediate elements under `Pintarray`. In `asmcomp/cmmgen.ml`, `transl_make_array` gives integer and address arrays a tag-zero block and float arrays a flat double payload. JVM [ArrayBlock](../core/src/main/java/org/ocaml4j/core/ArrayBlock.java) can permanently switch from `long[]` to `Object[]`, as when `Array.make n None` receives its first `Some x`. [Rt.ageti](../core/src/main/java/org/ocaml4j/core/compiled/Rt.java) reads primitives directly when possible, while `arrayGet` returns an object. [FloatBlock](../core/src/main/java/org/ocaml4j/core/FloatBlock.java) uses `double[]`. Where `scan_float_records` identifies a small all-float record unambiguously, the compiler can emit one `FRec1` through `FRec8` object with primitive fields. Constants, unmarshalled records and some inlined code can still use the array form.
4. **Strings and closures.** Native `runtime/alloc.c` → `caml_alloc_string` packs bytes and a trailing padding count into one block. JVM [MlString](../core/src/main/java/org/ocaml4j/core/MlString.java) wraps an arbitrary byte array. [BridgeValues](../core/src/main/java/org/ocaml4j/core/BridgeValues.java) converts Java strings through UTF-8 and clones byte arrays at the facade. Native closures encode code pointers and environment offsets in the block (`Code_val`, `Closinfo_val`). Generic [Clo](../core/src/main/java/org/ocaml4j/core/compiled/Clo.java) preserves those offsets with an object array and views for grouped functions. Typed single-function closures can hold captures directly.

## Representation compatibility

These constraints apply to every layout change.

* `Pintarray` alone cannot establish boolean element type. The backend uses unambiguous Typedtree application locations as hints. Accessors check the backing storage so aliases, literals and unmarshalled arrays can still use ordinary storage. An incompatible write widens the backing array to `Object[]` while preserving wrapper identity.
* Transient argument boxes and stored elements have different lifetimes. Box caching and storage conversions affect whether a specialized layout reduces allocation.
* For any new representation, test generic equality, hashing, comparison, Obj access, Marshal sharing, weak keys, interpreter crossings and the [C bridge](../core/src/main/java/org/ocaml4j/core/capi/CCall.java). The bridge reconstructs native words, preserves sharing and cycles, and copies mutations back. Replacing a mutable wrapper must preserve every observer's identity. Retain the existing integer wrap and float exception-sentinel behavior in [Rt](../core/src/main/java/org/ocaml4j/core/compiled/Rt.java).
* Use JVM allocation bytes, execution samples, GC time and throughput together. [GuestAllocations](../core/src/main/java/org/ocaml4j/core/GuestAllocations.java) estimates OCaml words for guest GC queries. It cannot measure the extra Java objects in this table.
