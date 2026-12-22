### graalvm: OpenJDK 64-Bit Server VM 25.0.2+10-jvmci-b01

median ms after warm-up (min); lower is better

| workload | OCaml (ocamljc) | Java | Scala 3 | Clojure | Renaissance's original |
|---|---:|---:|---:|---:|---:|
| fj-kmeans | 2678 (2654) | 1094 (1090) | 995 (991) | 2952 (2796) | 1098 (1087) |
| mnemonics | 837 (833) | 1612 (1601) | 1353 (1351) | 2472 (2466) | 1523 (1516) |
| par-mnemonics | 697 (693) | 1318 (1314) | 1129 (1123) | 2040 (2025) | 1205 (1193) |
| scala-kmeans | 209 (202) | 92 (91) | 93 (90) | 495 (491) | 92 (91) |

### hotspot: OpenJDK 64-Bit Server VM 25.0.5.1+2-LTS

median ms after warm-up (min); lower is better

| workload | OCaml (ocamljc) | Java | Scala 3 | Clojure | Renaissance's original |
|---|---:|---:|---:|---:|---:|
| fj-kmeans | 1734 (1704) | 1117 (1112) | 611 (607) | 1995 (1982) | 1126 (1120) |
| mnemonics | 949 (937) | 1240 (1231) | 1233 (1227) | 2549 (2540) | 1316 (1304) |
| par-mnemonics | 777 (773) | 1050 (1040) | 1060 (1045) | 2093 (2081) | 1082 (1076) |
| scala-kmeans | 263 (259) | 84 (83) | 100 (94) | 510 (503) | 88 (86) |

### openj9: Eclipse OpenJ9 VM 25.0.5.0.3+1-openj9-0.63.0

median ms after warm-up (min); lower is better

| workload | OCaml (ocamljc) | Java | Scala 3 | Clojure | Renaissance's original |
|---|---:|---:|---:|---:|---:|
| fj-kmeans | – | 881 (825) | 1540 (1534) | 2192 (2119) | 846 (840) |
| mnemonics | 1469 (1451) | 1266 (1257) | 1517 (1490) | 3278 (3272) | 1305 (1297) |
| par-mnemonics | 1232 (1219) | 1091 (1079) | 1243 (1231) | 2962 (2952) | 1017 (1008) |
| scala-kmeans | 219 (206) | 152 (151) | 367 (361) | 559 (550) | 250 (245) |
