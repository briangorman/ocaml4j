# Functor experiments

[User-defined functors, hash tables and priority queues](../results/2026-12-17/collections/README.md) covers the nested expansion prototype, two AWFY dictionaries, integer bucket fields and a shortest-path workload. The report includes reproduction commands.

## Integer Map and Set layouts

[Survey and results](../results/2026-12-17/survey/README.md)

Run from the repository root with a built compiler, core runtime, and standard library.

```sh
source env.sh
python3 backend/bench/functors/layout.py --iters 16 --forks 3 > /tmp/layout.csv
python3 backend/bench/functors/layout.py --iters 16 --forks 4 --focus > /tmp/focus.csv
```

Use `--only map` or `--only set` for one workload. Each Java process has a 2 GiB maximum heap. The first VM uses JAVA_HOME, the second HOTSPOT_HOME or the repository's Temurin default. Run on an idle machine for decisions about production changes.

[layout.py](layout.py) compiles the original [mapfunctor](../programs/mapfunctor.ml) and the corresponding [Set workload](setfunctor.ml) with the Java emitter. Each inserts 200,000 distinct permuted keys, looks them up, counts the nodes and folds the keys. The script checks cardinality, sum of values or hit count, and the fold checksum against a Python calculation. Misses, duplicates and escaping trees are outside this experiment.

The script clones only the generated workers reached by these closed workloads. It redirects the benchmark loops to those workers and recompiles every version with javac, including the control. The transformation depends on the generated Java shape. Inspect the workers again if the emitter changes.

| Stage | Cumulative change |
|---|---|
| control | Unmodified Java output. The comparison is already a direct Long.compare. |
| args | Pass long keys to add and lookup, including recursive calls. Box for storage. |
| node | Replace generic blocks with immutable nodes with direct field reads and a long height. Keys and values are still references. |
| key | Store long keys, also passing them unboxed during rebalancing. Map payloads remain generic. |
| value | Map only. Pass and store long payloads. Lookup and fold still use generic result or callback conventions. |
| compact | Narrow only the bounded tree height to int. All OCaml keys and payloads keep their full width. |
| checks | Remove two exception-result checks on recursive add calls. Only valid for the successful trace measured here. |

Focused runs repeat control, key and compact and add [a primitive persistent Java Map](PersistentMap.java) using the same insertion order, height tolerance, rotations and traversals. It uses null children and direct traversal without OCaml callbacks or runtime checks. The existing mutable Java TreeMap benchmark stays unchanged.

Each CSV row is a fresh fork. The order reverses every other fork. Time is the median of the second half. [Measure.java](Measure.java) counts JVM thread allocation from before main to shutdown, divided by **all** iterations. This includes startup. Focused runs include GC count and total collector milliseconds for the whole process. Class bytes include the tree unit and nested classes, including unused generic workers, or the Java peer and its node. They exclude the measurement wrapper and shared runtime.

These private node classes are incompatible with arbitrary OCaml code. Any production implementation must preserve polymorphic operations, sharing, Obj, Marshal, abstract types, separate compilation and exceptions. Restrict specialization to proven uses or supply a compatible generic representation.
