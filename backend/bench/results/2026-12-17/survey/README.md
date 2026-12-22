# December 17 performance survey

Commit `5dde4ee`, OCaml 5.5.2, GraalVM CE 25.0.2 and Temurin 25.0.5.1 on Linux x86-64. [December 16 survey](../../2026-12-16/README.md)

## Shipping compiler

| Comparison | GraalVM | HotSpot |
|---|---:|---:|
| [14 AWFY workloads](awfy.md), geometric mean time relative to Java | 1.61× | 1.59× |
| 17 peer cases, geometric mean of reported ratios to Java | 1.41× | 1.46× |
| [26 programs](compiled.txt), geometric mean of reported ratios to ocamlopt | 1.015× | — |
| Fresh JSON CLI, OCaml vs Java | 475 vs 110 ms | 548 vs 97 ms |
| Fresh JSON CLI, peak RSS, OCaml vs Java | 177 vs 108 MiB | 120 vs 63 MiB |

[AWFY iterations](awfy.csv) · [GraalVM peers](peers.md) · [HotSpot peers](stock.md) · [Renaissance](renaissance.md) · [Renaissance iterations](renaissance.csv)

AWFY used full inner sizes, one process per case and 20 iterations. The compiled suite used 20 iterations, the peers 12 with three cold JSON runs, and Renaissance five repetitions per case. Times use the latter half. Peer ratios count all worker and higher-order modes separately. The standalone suite now includes 26 programs, compared with 24 in the December 16 survey.

These are short survey runs. CPU groups were separate, but concurrent jobs shared the machine, memory bandwidth and caches. The results identify candidates for investigation. Comparing absolute times across dates or across harnesses cannot establish a speedup or regression. The compiler experiments below ran in temporary directories and did not change the survey binaries.

### Compiler and profiles

Median CPU time for 18 AWFY units was 303 ms [from source](src.csv) and 303 ms [from typed trees](cmt.csv), seven runs each. Only source includes launcher generation. The [incremental fixture](incremental.csv) passed three times. Median no-op time was 58 ms (54–75), leaf edit 112 ms (107–132), excluding Dune and process launch.

[Flight Recorder samples](profiles.csv) cover List, Towers, Queens, mapfunctor, hashtbl and knucleotide on both VMs. In mapfunctor, add and find_opt together account for 76% of GraalVM execution samples. Block5 accounts for 73% and 76% of sampled allocation weight on GraalVM and HotSpot. These samples motivated a layout experiment. They cannot predict its speedup.

## Functor representation

**Start with integer keys in persistent nodes.** The [focused runs](focus.csv) gave the following medians and ranges in ms across four alternating processes per version. Each process ran 16 iterations, scoring the last eight. Both workloads use the same key stream. They exercise two standard-library functors, not two independent applications.

| Workload and VM | Generated Java control | Primitive keys | Compact nodes | Persistent Java |
|---|---:|---:|---:|---:|
| Map, GraalVM | 143.5 (141–154) | 92.7 (91–102) | 84.5 (71–89) | 83.0 (82–85) |
| Map, HotSpot | 167.4 (139–178) | 106.3 (92–126) | 92.8 (85–103) | 58.0 (55–67) |
| Set, GraalVM | 161.2 (159–165) | 84.6 (75–92) | 78.2 (71–81) | — |
| Set, HotSpot | 138.6 (100–154) | 76.3 (61–89) | 60.6 (54–81) | — |

Primitive keys include specialized node access and unboxed key arguments. Map values remain generic. Compact also uses 32-bit heights and, for Map, unboxed long values. Compact Map overlaps the persistent Java peer on GraalVM, while taking 1.60× its time on HotSpot. The standard peer suite uses a mutable TreeMap, which avoids path copying.

| Median allocation per iteration, MB | Control | Key | Compact | GC ms per 16 iterations, control → compact |
|---|---:|---:|---:|---:|
| Map, GraalVM | 157.1 | 150.1 | 145.9 | 79.5 → 54.5 |
| Map, HotSpot | 154.9 | 150.3 | 145.5 | 82.5 → 51.0 |
| Set, GraalVM | 154.8 | 145.4 | 117.6 | 71.5 → 42.0 |
| Set, HotSpot | 154.8 | 145.3 | 117.5 | 69.5 → 35.5 |

The [initial breakdown](layout.csv) used three processes per version. Map argument unboxing alone gave ratios of 0.90× and 1.20× with overlapping ranges. A different node with boxed keys gave 0.86× and 0.96×. Unboxing keys produced the clearest cross-workload result in the repeats. The magnitude varies considerably, particularly for Map on HotSpot. Unboxing Map values while retaining long heights **increased** allocation to 174 and 173 MB. A smaller height needs a proof of range. Removing two recursive exception checks gave mixed results.

The compact clones add 4,948 class bytes for Map and 4,494 for Set. This counts the private experiment alongside the original generated workers. It cannot predict production code size. [Variant definitions and reproduction](../../../functors/README.md) describe the copies and the [Java peer](../../../functors/PersistentMap.java).

**Next compiler experiment.** Preserve the identity of a known functor argument through expansion and count node creation and access sites where its key representation is unambiguous. Include rebalance, fold, aliases and separately compiled uses. Start with keys only. Test abstract keys, custom comparators, escaped modules, mixed payloads and interoperability with generic code. Distinguish a proof of key type from permission to change the layout. Measure the resulting direct-emitter code on unchanged applications before enabling it.

## Recursive checks

The [probe](../../../recursive_checks.py) recompiles temporary copies of the generated Java. It rotates variants over three forks per VM, uses the full AWFY inputs and 100 checked iterations, and takes the median of the final 50. Each ratio below compares medians to the control in the same run. Removing checks is unsafe in general. Queens has no exception-result tests in the probed unit.

| Benchmark | [No poll](checks.csv), GraalVM / HotSpot | [No exception checks](checks.csv) | [Countdown](countdown.csv) |
|---|---:|---:|---:|
| List | 0.93× / 0.86× | 0.99× / 1.04× | 0.93× / 1.06× |
| Towers | 0.97× / 0.97× | 1.00× / 0.99× | 1.00× / 1.00× |
| Queens | 1.00× / 0.81× | — | 1.03× / 1.03× |

The countdown calls Rt.poll every 1,024 iterations like the current counter. It helped List on GraalVM but hurt it on HotSpot. Keep the current implementation. The variation between the two control runs, especially for List on HotSpot, also argues for caution. No exception-check change delivered a consistent win. Look next at list traversal, disk links and boolean-array access.

## Reproduce

Use a built checkout and fresh output paths. The original run pinned AWFY and recursive probes to CPUs 0–5, the compiled suite and compiler probes to 6–9, peers to 10–13, Renaissance to 14–21, layout to 22–25 and the later focused run to 6–11. The commands below run serially to reduce contention. The standard benchmark scripts place intermediate builds under backend/_build.

```bash
source env.sh
out=$(mktemp -d)
b=backend/bench
python3 "$b/awfy/run.py" --iterations 20 --results "$out/awfy"
python3 "$b/run.py" --iters 20 > "$out/compiled.txt"
python3 "$b/peers.py" --cold-runs 3 --md "$out/peers.md"
python3 "$b/peers.py" --cold-runs 3 --tag stock --java "$HOME/.local/opt/jdk-25.0.5.1+2/bin/java" --md "$out/stock.md"
RESULTS_DIR="$out/ren" REPETITIONS=5 "$b/renaissance/run.sh" all
python3 "$b/phases.py" > "$out/src.csv"
python3 "$b/phases.py" --cmt > "$out/cmt.csv"
for i in 1 2 3; do OCAMLJ_BENCH_INCREMENTAL=1 scripts/capped.sh backend/incremental-test.sh; done
"$b/profile.sh" "$out/jfr" mapfunctor List Queens Towers hashtbl knucleotide
java "$b/ProfileSummary.java" "$out"/jfr/*.jfr > "$out/profiles.csv"
python3 "$b/functors/layout.py" --iters 16 --forks 3 > "$out/layout.csv"
python3 "$b/functors/layout.py" --iters 16 --forks 4 --focus > "$out/focus.csv"
python3 "$b/recursive_checks.py" > "$out/checks.csv"
python3 "$b/recursive_checks.py" --countdown > "$out/countdown.csv"
```
