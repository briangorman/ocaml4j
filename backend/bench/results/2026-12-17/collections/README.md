# User-defined functors, hash tables and priority queues

December 17, 2026 · [Previous Map and Set experiments](../survey/README.md#functor-representation)

**Recommendation.** First fix nested functor expansion across signatures. Then carry key types into specialized workers and storage. The largest new opportunity was a priority queue backing array. The strongest constraint on a general solution came from DeltaBlue, which uses two different value types with the same dictionary instance.

These are experiments against `5dde4ee`. The compiler and runtime in the checkout are unchanged. Times are median milliseconds per iteration across fresh processes on GraalVM CE 25.0.2 and Temurin 25.0.5.1 (HotSpot). Parentheses give the process range where shown. Every program checked its result. None of the private representations are safe for arbitrary OCaml programs.

## Nested user-defined functors

The compiler already expands many top-level, closed user functors across compilation units. For example, both AWFY dictionaries below expand. A signature can add a wrapper around a functor. When the wrapped functor refers to another functor by a free identifier, [the current importer](../../../../functor_inline.ml) renames the first level's identifiers but misses the next level. An application inside that second body cannot be resolved reliably.

The [experimental patch](../../../functors/nested.patch) renames dependencies lazily at each level reached by expansion. It uses existing labels and size limits. It contains no names of particular functors or types. [The test](../../../functors/nested.py) builds a separate compiler, leaving the checkout alone.

* [Ranked](../../../functors/wrappers/ranked.ml) wraps a custom scoring functor behind an [interface](../../../functors/wrappers/ranked.mli). The [client](../../../functors/wrappers/client.ml) creates three instances. Generated Java went from three wrapper calls to one, the explicit `[@inlined never]` call. Both emitters matched native OCaml with independent mutable state and exception identity and passed JVM verification.
* [Dijkstra with Pqueue.MakeMin(Int)](../../../functors/shortest.ml) now has the sift workers in its client class. With the direct emitter the [four-fork comparison](nested.csv) gave 20.38 (20.32–20.65) → 19.98 (19.76–20.33) on GraalVM and 29.45 (28.76–30.18) → 27.58 (27.29–28.12) on HotSpot. The GraalVM difference is small. Expanding the wrapper alone explains little of the storage opportunity.

The disposable compiler passed the compiler integration suite and 83 of 83 differential tests on each JVM. Self-hosting and the upstream OCaml suite remain to be checked before merging the prototype. For the integration tests, apply nested.patch inside the disposable backend directory and build ocamljc.exe as in nested.py. Set OCAMLJC to that executable and JSTD to a fresh path in the temporary workspace, then run backend/compiler-test.sh and backend/difftest.sh from the checkout.

## Priority queue

The graph has 65,536 vertices with six outgoing edges per vertex, deterministic weights and a ring ensuring connectivity. A packed integer priority orders distance then vertex. Native OCaml supplies the pop count, ordered digest and sum of shortest distances. The JVM runs check all three.

| [Four forks](priority.csv), 32 iterations | GraalVM | HotSpot |
|---|---:|---:|
| Pqueue.MakeMin(Int) | 20.82 | 29.85 |
| Equivalent MakeMinPoly, expanded | 20.07 | 28.66 |
| Private Object[] | 21.23 | 20.67 |
| Private long[] | 9.95 | 15.49 |

[The probe](../../../functors/priority.py) redirects the expanded Dynarray operations to a private growable buffer. Both private variants use the same capacity policy and omit logical bounds and generic Dynarray handling on valid accesses. The generated heap algorithm stays in place. Comparing Object[] with long[] isolates storage and conversion costs better than comparing with stock.

| [Six-fork repeat](sift.csv), 32 iterations | GraalVM | HotSpot | MB/iteration, GraalVM / HotSpot |
|---|---:|---:|---:|
| Stock | 20.94 (20.33–22.21) | 29.92 (28.74–37.20) | 5.4 / 5.1 |
| long[], boxed reads | 10.07 (9.87–10.83) | 15.95 (15.36–17.59) | 7.1 / 9.1 |
| long[], primitive sift reads | 10.02 (9.63–10.90) | 10.33 (9.93–15.57) | 6.7 / 6.2 |

Keeping values primitive across the four sift reads, comparisons and moves helped HotSpot. Total measured allocation still **increased** over stock. Further work should measure boxing at add, get-min and pop boundaries. A production optimization must handle capacity changes, empty and invalid accesses, generic aliases and callbacks.

## Hashtbl.Make(Int) and a user-defined table

[The experiment](../../../functors/buckets.py) applies the existing [integer workload](../../../programs/hashtbl.ml) to a functor instance. It inserts 200,000 entries with replace, finds each five times and removes 100,001. The stock functor uses Int.hash. In [five forks](buckets.csv) expansion reduced median time from 57.57 to 38.88 on GraalVM and 54.15 to 34.22 on HotSpot. Allocation fell from 83 to 45 MB. The first GraalVM fork was unusually slow.

For a controlled comparison the script builds a separate OCaml unit from the installed 5.5.2 Hashtbl source. It puts the bucket type, lookup, replace, removal and resizing paths inside a user functor. Creation uses the known size 16 and seed zero. This is a subset with a different compilation boundary. Use its own abstract version as the control.

| [User functor, four forks](user.csv), 32 iterations | GraalVM | HotSpot | MB/iteration, GraalVM / HotSpot |
|---|---:|---:|---:|
| Abstract key, generic fields | 35.04 (34.94–51.29) | 41.00 (36.51–49.36) | 45.1 / 45.1 |
| Key constrained to int, generic fields | 35.60 (35.35–36.27) | 41.55 (37.63–45.99) | 16.1 / 15.7 |
| Explicit int key field | 34.01 (33.22–34.64) | 39.88 (36.01–40.28) | 15.6 / 15.5 |
| Explicit int key and value fields | 30.58 (30.23–31.10) | 32.34 (30.64–48.33) | 10.8 / 10.7 |

The compiler emitted Block3 for abstract insertion, TRec.R3_1 with only the type constraint, and TRec.R3_3 for both integer fields. The constraint alone already recovered much of the allocation. The strongest case for unboxing both fields is the roughly 76% allocation reduction. HotSpot timing ranges overlap. A user of Hashtbl.Make(Int) can still store any payload. Unboxing that payload needs a separate proof for the particular table.

## User-defined identity dictionaries

[Som.Dictionary.Identity](../../../awfy/ocaml/som.ml) supplies physical equality to Dictionary.Make. [The probe](../../../functors/dictionary.py) tests disabling expansion for this application, then tries cheaper field reads and private entry classes in generated Java. Each result uses three forks of 100 full AWFY iterations.

| Variant | [Havlak](havlak.csv) GraalVM / HotSpot | [DeltaBlue](deltablue.csv) GraalVM / HotSpot |
|---|---:|---:|
| Expansion disabled | 40.52 / 38.89 | 13.66 / 8.96 |
| Current expansion | 34.64 / 36.02 | 12.31 / 9.20 |
| Skip array and option materialization checks | 34.38 / 35.28 | 14.22 / 9.92 |
| Private entry with reference value | 35.02 / 35.39 | 12.91 / 9.27 |
| Private entry with integer value | 33.63 / 34.87 | — |

Havlak benefits from the existing expansion. Integer fields saved another 6 MB per iteration (183 → 177 MB), but the timing ranges overlap. DeltaBlue showed no consistent improvement. Its [two tables](../../../awfy/ocaml/deltablue.ml) hold integers and strength records respectively, so the integer-only variant was deliberately excluded. A single specialization keyed by functor instance would be unsound.

## Method and reproduction

All measurements use a 2 GiB initial and maximum heap. Each fork rotates the starting variant. Each process contributes the median of its second half. The CSV files contain process times, total JVM thread allocation divided by all iterations including startup, and total collector time in ms. The runs shared a host and some overlapped on separate CPU groups. Treat small differences as unresolved. All probes use the Java emitter and javac except the direct-emitter nested timing comparison. Run serially on a quiet host before production decisions.

From a built checkout with the OCaml 5.5.2 standard library sources installed alongside ocamlopt, both JDKs, Dune and patch available:

```bash
source env.sh
out=$(mktemp -d)
b=backend/bench/functors
python3 "$b/dictionary.py" Havlak > "$out/havlak.csv"
python3 "$b/dictionary.py" DeltaBlue > "$out/deltablue.csv"
python3 "$b/buckets.py" > "$out/buckets.csv"
python3 "$b/buckets.py" --user-only --forks 4 --iters 32 --inspect "$out" > "$out/user.csv"
python3 "$b/priority.py" > "$out/priority.csv"
python3 "$b/priority.py" --sifts --forks 6 > "$out/sift.csv"
python3 "$b/nested.py" > "$out/nested.csv"
```
