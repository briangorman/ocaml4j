### graalvm

median ms per iteration after warm-up (the second half of the iterations); lower is better

| benchmark | OCaml (ocamljc) | Java |
|---|---:|---:|
| DeltaBlue | 9.04 | **4.63** |
| Richards | 51.93 | **38.08** |
| Json | 50.25 | **23.60** |
| CD | 23.21 | **19.31** |
| Havlak | 33.86 | **20.85** |
| Bounce | 9.99 | **8.08** |
| List | 24.57 | **9.17** |
| Mandelbrot | **26.72** | 26.88 |
| NBody | 10.21 | **10.12** |
| Permute | 15.12 | **10.78** |
| Queens | 15.64 | **5.54** |
| Sieve | 23.77 | **22.02** |
| Storage | 31.21 | **20.24** |
| Towers | 25.57 | **10.99** |
| **geometric mean, ÷ Java** | 1.57× | 1.00× |

### hotspot

median ms per iteration after warm-up (the second half of the iterations); lower is better

| benchmark | OCaml (ocamljc) | Java |
|---|---:|---:|
| DeltaBlue | 8.64 | **6.45** |
| Richards | 46.29 | **31.81** |
| Json | **33.19** | 36.93 |
| CD | 24.53 | **17.38** |
| Havlak | 35.17 | **19.59** |
| Bounce | 11.40 | **9.39** |
| List | 22.13 | **11.65** |
| Mandelbrot | **24.55** | 24.69 |
| NBody | 12.19 | **9.60** |
| Permute | 18.16 | **12.46** |
| Queens | 18.27 | **8.52** |
| Sieve | 19.00 | **15.64** |
| Storage | 35.72 | **19.75** |
| Towers | 25.85 | **9.52** |
| **geometric mean, ÷ Java** | 1.48× | 1.00× |
