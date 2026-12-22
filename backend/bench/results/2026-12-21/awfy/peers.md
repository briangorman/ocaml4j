### graalvm

median ms per iteration after warm-up (the second half of the iterations); lower is better

| benchmark | Scala 3 | Clojure | OCaml (ocamlopt) |
|---|---:|---:|---:|
| DeltaBlue | **7.18** | 8.05 | 12.22 |
| Richards | **40.26** | 54.67 | 63.03 |
| Json | **23.50** | 29.58 | 49.12 |
| CD | **16.19** | 26.78 | 41.03 |
| Havlak | **20.39** | 31.85 | 122.93 |
| Bounce | **6.87** | 10.91 | 25.26 |
| List | **9.10** | 15.71 | 20.05 |
| Mandelbrot | 26.84 | **26.57** | 26.11 |
| NBody | **10.11** | 10.34 | 9.84 |
| Permute | **10.86** | 14.64 | 17.06 |
| Queens | **5.70** | 12.66 | 14.72 |
| Sieve | **15.80** | 18.45 | 25.60 |
| Storage | 20.04 | **18.25** | 99.56 |
| Towers | **11.05** | 12.20 | 33.77 |

### hotspot

median ms per iteration after warm-up (the second half of the iterations); lower is better

| benchmark | Scala 3 | Clojure | OCaml (ocamlopt) |
|---|---:|---:|---:|
| DeltaBlue | **7.62** | 8.00 | 12.22 |
| Richards | **34.53** | 47.66 | 63.03 |
| Json | **39.78** | 46.96 | 49.12 |
| CD | **16.50** | 20.37 | 41.03 |
| Havlak | **19.32** | 26.57 | 122.93 |
| Bounce | **9.60** | 13.85 | 25.26 |
| List | **9.45** | 14.52 | 20.05 |
| Mandelbrot | **24.68** | 24.80 | 26.11 |
| NBody | 10.54 | **9.50** | 9.84 |
| Permute | **12.42** | 12.82 | 17.06 |
| Queens | **8.49** | 12.93 | 14.72 |
| Sieve | 19.97 | **18.67** | 25.60 |
| Storage | **17.03** | 18.70 | 99.56 |
| Towers | **10.19** | 12.84 | 33.77 |
