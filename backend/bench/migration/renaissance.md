### graalvm: OpenJDK 64-Bit Server VM 25.0.2+10-jvmci-b01

median ms after warm-up (min); lower is better

| workload | OCaml (ocamljc) | Java | Scala 3 | Clojure | Renaissance's original |
|---|---:|---:|---:|---:|---:|
| fj-kmeans | 2824 (2814) | 2122 (2033) | 3251 (3222) | 6703 (6244) | 3049 (3031) |
| mnemonics | 2190 (1967) | 4284 (3818) | 3659 (3647) | 5617 (5470) | 3447 (3208) |
| par-mnemonics | 1634 (1631) | 2781 (2604) | 2684 (2633) | 4993 (4920) | 1826 (1791) |
| scala-kmeans | 229 (226) | 124 (122) | 125 (123) | 826 (825) | 122 (119) |
