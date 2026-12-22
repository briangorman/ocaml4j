# JVM emission on Linux

> **Historical.** The `ir-java` and `class` emitters measured here were removed on December 16, 2026.
> `ocamljc` now writes every class directly.

December 16, 2026 · x86-64 · GraalVM CE 25.0.2 · OCaml 5.5.2

All three modes passed all 14 AWFY workloads. This is one fork per mode,
with 10 iterations per workload. Treat the results as a short comparison.
See the [raw samples](linux.json) and [measurement guide](../../README.md#measuring-emitters).

```sh
source env.sh
(cd backend && dune build)
scripts/capped.sh -m 8G -t 700 python3 backend/bench/emitters.py --iterations 10 --forks 1
```

## Compiling the 18 modules together

The initial Linux class emitter built Json_data directly and passed 17
sources to javac. The updated emitter builds Json_data, Sieve, Permute and
Queens directly. It also emits the launcher and initializer dispatch.

| Measurement | Java | IR Java | Class |
|---|---:|---:|---:|
| ocamljc, median of 5 (ms) | 168.5 | 171.9 | 194.6 |
| Fresh javac, one invocation (ms) | 1484.5 | 1559.6 | 1404.4 |
| Warm javac, median of last 4 (ms) | 240.2 | 240.7 | 173.4 |
| Sum with fresh javac (ms) | 1653.0 | 1731.5 | 1599.0 |
| Sum with warm javac (ms) | 408.7 | 412.6 | 368.0 |
| Java sources | 19 | 19 | 14 |
| Java bytes | 650894 | 652625 | 548649 |
| Class bytes | 649411 | 644753 | 612063 |

The sums estimate compiler time. They exclude the driver, the standard
library build and compile-server transport. Class mode lowered 96 of
372 functions, including 79 in companion classes. The most common
fallback was a call needing exception or tail-call handling (102 functions).

## Running the workloads

Each cell is the median time in milliseconds for iterations 6–10.
The last row is the geometric mean across workloads.

| Workload | Java | IR Java | Class |
|---|---:|---:|---:|
| DeltaBlue | 17.02 | 18.96 | 18.79 |
| Richards | 53.61 | 57.93 | 56.93 |
| Json | 50.15 | 52.33 | 52.47 |
| CD | 30.27 | 29.82 | 27.83 |
| Havlak | 62.80 | 65.07 | 80.62 |
| Bounce | 12.00 | 12.21 | 11.88 |
| List | 25.78 | 27.10 | 27.63 |
| Mandelbrot | 26.89 | 26.81 | 26.84 |
| NBody | 10.04 | 10.07 | 10.22 |
| Permute | 15.87 | 15.68 | 15.46 |
| Queens | 16.86 | 17.66 | 17.60 |
| Sieve | 29.47 | 26.14 | 26.67 |
| Storage | 32.77 | 33.47 | 34.40 |
| Towers | 25.52 | 25.62 | 25.74 |
| Geometric mean | 25.45 | 25.92 | 26.23 |

Class mode cut estimated warm compilation time by 10% in this run. The
runtime geometric mean increased by 3%. Havlak had the largest slowdown
(28%), while Sieve ran 9.5% faster. Repeat with multiple forks before
using these differences to choose a default.

During development, lowering records to generic blocks boxed Permute's
integer counter on every update. Reusing the typed record layout cut
class-mode allocation from 2.07 GB to 17.4 MB over ten iterations.
Preserving the LongRef representation for mutable integers cut Richards
from 500 MB to 23.9 MB. The final Java measurements were 17.5 MB and
23.9 MB respectively. Allocation includes warm-up and all JVM threads.
