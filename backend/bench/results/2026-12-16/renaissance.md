### graalvm: OpenJDK 64-Bit Server VM 25.0.2+10-jvmci-b01

median ms after warm-up (min); lower is better

| workload | OCaml (ocamljc) | Java | Scala 3 | Clojure | Renaissance's original |
|---|---:|---:|---:|---:|---:|
| fj-kmeans | 2074 (1950) | 1620 (1618) | 1187 (1162) | 5745 (5136) | 1693 (1565) |
| mnemonics | 1181 (1152) | 2002 (1855) | 2006 (1780) | 3508 (3219) | 1842 (1804) |
| par-mnemonics | 925 (879) | 1905 (1726) | 1740 (1696) | 2498 (2451) | 1570 (1486) |
| scala-kmeans | 286 (285) | 127 (125) | 119 (112) | 568 (566) | 111 (110) |

### hotspot: OpenJDK 64-Bit Server VM 25.0.5.1+2-LTS

median ms after warm-up (min); lower is better

| workload | OCaml (ocamljc) | Java | Scala 3 | Clojure | Renaissance's original |
|---|---:|---:|---:|---:|---:|
| fj-kmeans | 2107 (2040) | 1755 (1600) | 1050 (1020) | 2659 (2615) | 1434 (1421) |
| mnemonics | 1092 (1082) | 1821 (1627) | 1685 (1670) | 2936 (2936) | 1547 (1527) |
| par-mnemonics | 853 (853) | 1252 (1242) | 1306 (1195) | 2414 (2340) | 1538 (1398) |
| scala-kmeans | 341 (335) | 104 (103) | 127 (123) | 557 (554) | 118 (116) |
