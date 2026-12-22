# Havlak: buffers of references

The baseline is b7b097e. Benchmark sources are unchanged and the compiler uses stock OCaml 5.5.2.

| VM | Baseline ms | Now ms | Time saved | MB per iteration |
|---|---:|---:|---:|---:|
| GraalVM | 50.73 | 41.04 | 19% | 223.5 → 196.3 |
| HotSpot | 48.24 | 42.98 | 11% | 223.5 → 196.1 |

Medians of three processes, each the median of its last 50 of 100 iterations ([paired runs](paired.csv), order reversed in the second round). Scala 3 took 21.3 on both VMs in the [layout experiments](../../2026-12-16/havlak-arch/README.md).

## What changed

1. **Filling small arrays.** `Array.make` writes every slot, and in a loop each write has a GC barrier. `ArrayBlock.filled` uses array literals for sizes 1 to 16 and 20, whose stores initialise a new object and need none. The values are the same.
2. **Closed closures are shared.** A function without free variables used to get a new closure each time its definition ran (`Set.identity`'s equality). `Code.closed` makes it once, as ocamlopt's static closures.
3. **Bare arrays in buffers.** A typed record's field declared `'a array` can hold an `Object[]` without its `ArrayBlock` ([raw_storage.ml](../../../../raw_storage.ml), [TRec](../../../../../core/src/main/java/org/ocaml4j/core/TRec.java)). Array primitives use it directly. Any other read wraps it and leaves the wrapper in the field with a compare-and-set, so every reader sees one array. This needs no proof about the code sharing the record.
4. **Array.blit** between reference arrays tests for them first.

## What the measurements ruled out

Splitting the hand-written Vector and Set variant showed where its gain came from. None of it needs the element type at a call site, so **the type analysis planned as step 1 was not built**: specialising the 11 reads gained nothing in the fork and nothing here.

| Part of the hand-written variant | GraalVM ms | HotSpot ms |
|---|---:|---:|
| Generic calls, blit, allocation | 5 | 7 |
| 24-byte record instead of 48 | 3 | 3 |
| No `ArrayBlock` | 2.5 | 4.5 |
| Spare slots left null | 2.3 | 1.2 |

These are from two processes per variant, measured with literal fills already in place.

- **Bare arrays everywhere** made Hashtbl's lookups 8 to 20% slower: its field holds either form after a resize, and one long-lived bucket array gains nothing. Hence `'a array` only.
- **Inlining closures that only forward to another function** gained about 1%, within noise.
- **Compact object headers** did not help Havlak.

## Other programs

- AWFY, three processes each: DeltaBlue on GraalVM 0.73×, Storage on HotSpot 0.94×, the others within 4%. DeltaBlue on HotSpot varies between about 9 and 13 ms in both builds.
- Standalone programs: fannkuch is about 3% slower on HotSpot, in six runs out of six. Its compiled code is unchanged except for creating closures at startup, and restoring the original array accessors does not change it. The cause is not known. Others within noise on repeated runs.

## Checks

80 differential tests, compiler integration, core unit tests, emitter verification and self-hosting pass. The upstream suite has 416 passes, 28 expected failures and 248 skips, as before. All five Havlak sizes verify on both VMs. New tests: [record_arrays.ml](../../../../../tests/ocaml/basic/record_arrays.ml) (identity, aliasing, copies, generic operations, bounds) and [record_arrays_domains.ml](../../../../../tests/ocaml/stdlib/record_arrays_domains.ml) (concurrent first reads).

## Next

The dictionary. Its hash, equality and search loops reach `custom_hash` and `equal` through the functor's closure environment, across units. The hand-written version saved 13% and 12%. It needs a functor body specialised for a known argument. Then the node and finder records (4% and 9%).
