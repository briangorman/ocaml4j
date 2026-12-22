| program | measures | ocamljc | java | scala 3 | clojure | ocamlopt | ocamljc ÷ java |
|---|---|---:|---:|---:|---:|---:|---:|
| fib | recursive calls | **1.7** | 2.9 | 2.7 | 2.4 | 2.6 | 0.60× |
| binarytrees | allocation, GC | **47.8** | 64.0 | 60.9 | 89.9 | 58.5 | 0.75× |
| nbody | float arithmetic, mutable records | **8.6** | 9.3 | 10.7 | 9.8 | 8.5 | 0.93× |
| spectralnorm | float arrays, small calls | 7.4 | 7.2 | **6.2** | 10.1 | 17.7 | 1.03× |
| fannkuch | int arrays | 205.7 | 182.8 | 180.6 | **172.1** | 234.9 | 1.13× |
| mapfunctor | persistent balanced-tree map | 236.8 | **53.1** | 347.0 | 291.1 | 163.9 | 4.46× |
| hashtbl | hash table with int keys | 141.8 | **68.3** | 99.5 | 237.8 | 81.6 | 2.08× |
| polylist | map/filter/fold over lists | 40.5 | **25.2** | 34.6 | 69.4 | 18.6 | 1.61× |
| knucleotide | byte strings and hash-table updates | 520.7 | **276.1** | 370.2 | 349.5 | 339.4 | 1.89× |
| boyer | symbolic term rewriting | 126.0 | 94.2 | **90.5** | 566.4 | 162.5 | 1.34× |
| parallelwordcount/1 | worker-local maps and merge | 15.5 | 4.2 | **4.0** | 6.7 | 15.4 | 3.73× |
| parallelwordcount/2 | worker-local maps and merge | 15.0 | **3.0** | 3.5 | 4.2 | 10.6 | 5.05× |
| parallelwordcount/4 | worker-local maps and merge | 14.2 | 5.1 | **2.8** | 4.3 | 13.0 | 2.80× |
| higherorder/known | function dispatch and closure allocation | 1.0 | 1.0 | **0.9** | 1.1 | 1.1 | 0.99× |
| higherorder/dynamic | function dispatch and closure allocation | 1.1 | **1.0** | 1.0 | 1.3 | 1.8 | 1.11× |
| higherorder/escaping | function dispatch and closure allocation | 3.5 | **3.1** | 3.5 | 3.2 | 3.4 | 1.13× |
| jsoncli | parse, filter, and aggregate JSON lines | 9.3 | 4.3 | **3.9** | 4.0 | 3.8 | 2.17× |

## JSON CLI, fresh process

| language | wall time (ms) | peak RSS (MiB) |
|---|---:|---:|
| ocamlopt | 9.0 [8.1–10.4] | 6.5 |
| ocamljc | 483.5 [458.3–500.0] | 181.7 |
| java | 109.1 [109.1–130.6] | 114.0 |
| scala 3 | 278.6 [254.7–308.7] | 136.5 |
| clojure | 619.5 [614.4–655.8] | 173.7 |
