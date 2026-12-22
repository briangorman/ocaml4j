### graalvm: OpenJDK 64-Bit Server VM 25.0.2+10-jvmci-b01

median ms after warm-up (min); lower is better

| workload | OCaml (ocamljc) | Java | Scala 3 | Clojure | Renaissance's original |
|---|---:|---:|---:|---:|---:|
| fj-kmeans | 1654 (1638) | 1347 (1330) | 1442 (1410) | 3946 (3907) | 1312 (1306) |
| mnemonics | 865 (819) | 1746 (1737) | 1435 (1417) | 3059 (3009) | 1621 (1563) |
| par-mnemonics | 840 (822) | 1523 (1423) | 1344 (1306) | 2244 (2168) | 1349 (1313) |
| scala-kmeans | 236 (235) | 105 (104) | 106 (105) | 560 (560) | 105 (105) |

### hotspot: OpenJDK 64-Bit Server VM 25.0.5.1+2-LTS

median ms after warm-up (min); lower is better

| workload | OCaml (ocamljc) | Java | Scala 3 | Clojure | Renaissance's original |
|---|---:|---:|---:|---:|---:|
| fj-kmeans | 1668 (1668) | 1287 (1265) | 896 (892) | 2373 (2331) | 1216 (1198) |
| mnemonics | 961 (954) | 1432 (1403) | 1508 (1465) | 2745 (2723) | 1463 (1457) |
| par-mnemonics | 826 (800) | 1254 (1228) | 1237 (1219) | 2321 (2265) | 1100 (1094) |
| scala-kmeans | 163 (155) | 88 (85) | 92 (92) | 477 (475) | 89 (89) |
