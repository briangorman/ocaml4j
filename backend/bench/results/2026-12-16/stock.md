| program | measures | ocamljc | java | scala 3 | clojure | ocamlopt | ocamljc ÷ java |
|---|---|---:|---:|---:|---:|---:|---:|
| fib | recursive calls | **1.8** | 1.8 | 3.2 | 2.4 | 2.8 | 0.97× |
| binarytrees | allocation, GC | **48.6** | 76.2 | 61.1 | 95.4 | 62.3 | 0.64× |
| nbody | float arithmetic, mutable records | 11.5 | **8.1** | 13.5 | 11.6 | 8.5 | 1.41× |
| spectralnorm | float arrays, small calls | 6.0 | **5.7** | 6.2 | 9.3 | 17.1 | 1.07× |
| fannkuch | int arrays | 204.4 | **186.3** | 190.0 | 205.0 | 217.4 | 1.10× |
| mapfunctor | persistent balanced-tree map | 262.4 | **68.4** | 252.6 | 309.2 | 178.3 | 3.84× |
| hashtbl | hash table with int keys | 174.7 | 112.7 | **81.3** | 234.4 | 164.5 | 1.55× |
| polylist | map/filter/fold over lists | 56.1 | **34.5** | 38.2 | 47.6 | 16.3 | 1.63× |
| knucleotide | byte strings and hash-table updates | 441.1 | **210.3** | 293.1 | 215.4 | 418.5 | 2.10× |
| boyer | symbolic term rewriting | 101.3 | 78.7 | **65.2** | 402.4 | 149.1 | 1.29× |
| parallelwordcount/1 | worker-local maps and merge | 12.5 | 3.8 | **3.1** | 4.4 | 13.4 | 3.26× |
| parallelwordcount/2 | worker-local maps and merge | 6.5 | **1.9** | 2.1 | 2.6 | 6.8 | 3.40× |
| parallelwordcount/4 | worker-local maps and merge | 8.9 | **1.5** | 1.7 | 1.8 | 7.7 | 6.10× |
| higherorder/known | function dispatch and closure allocation | 0.9 | 0.8 | **0.8** | 0.9 | 1.1 | 1.04× |
| higherorder/dynamic | function dispatch and closure allocation | 1.0 | **0.9** | 0.9 | 1.0 | 1.1 | 1.18× |
| higherorder/escaping | function dispatch and closure allocation | 3.3 | 3.0 | **2.9** | 3.0 | 3.0 | 1.08× |
| jsoncli | parse, filter, and aggregate JSON lines | 7.5 | 3.0 | 3.1 | **2.4** | 3.2 | 2.48× |

## JSON CLI, fresh process

| language | wall time (ms) | peak RSS (MiB) |
|---|---:|---:|
| ocamlopt | 7.2 [7.1–7.7] | 6.5 |
| ocamljc | 367.2 [358.8–379.6] | 124.5 |
| java | 68.1 [67.1–70.6] | 62.9 |
| scala 3 | 199.1 [198.2–201.2] | 86.5 |
| clojure | 586.2 [559.7–588.9] | 109.9 |
