| program | measures | ocamljc | java | scala 3 | clojure | ocamlopt | ocamljc ÷ java |
|---|---|---:|---:|---:|---:|---:|---:|
| fib | recursive calls | **1.6** | 1.6 | 1.8 | 2.0 | 2.4 | 0.98× |
| binarytrees | allocation, GC | 38.1 | **35.3** | 39.2 | 78.4 | 55.1 | 1.08× |
| nbody | float arithmetic, mutable records | 10.0 | **7.6** | 11.9 | 9.8 | 7.7 | 1.31× |
| spectralnorm | float arrays, small calls | 5.6 | **5.5** | 5.6 | 7.2 | 15.8 | 1.02× |
| fannkuch | int arrays | 199.9 | **173.8** | 177.0 | 177.9 | 213.8 | 1.15× |
| mapfunctor | persistent balanced-tree map | 143.5 | **32.2** | 155.3 | 205.8 | 94.0 | 4.45× |
| hashtbl | hash table with int keys | 62.1 | **36.4** | 52.5 | 113.7 | 53.4 | 1.71× |
| polylist | map/filter/fold over lists | **20.4** | 21.5 | 26.2 | 40.5 | 13.5 | 0.95× |
| knucleotide | byte strings and hash-table updates | 319.3 | **230.8** | 265.8 | 245.8 | 300.0 | 1.38× |
| boyer | symbolic term rewriting | 97.7 | 77.4 | **67.2** | 383.9 | 143.1 | 1.26× |
| parallelwordcount/1 | worker-local maps and merge | 11.0 | 3.8 | **2.1** | 4.2 | 13.0 | 2.94× |
| parallelwordcount/2 | worker-local maps and merge | 5.9 | 2.1 | **1.7** | 2.4 | 6.9 | 2.86× |
| parallelwordcount/4 | worker-local maps and merge | 5.8 | **1.5** | 1.6 | 2.1 | 6.9 | 3.81× |
| higherorder/known | function dispatch and closure allocation | 0.8 | 0.8 | **0.8** | 0.8 | 1.0 | 1.04× |
| higherorder/dynamic | function dispatch and closure allocation | 1.1 | **0.8** | 0.8 | 0.9 | 1.4 | 1.29× |
| higherorder/escaping | function dispatch and closure allocation | **3.0** | 3.0 | 3.1 | 3.1 | 2.8 | 1.00× |
| jsoncli | parse, filter, and aggregate JSON lines | 4.5 | 6.4 | 3.5 | **2.8** | 3.3 | 0.71× |

## JSON CLI, fresh process

| language | wall time (ms) | peak RSS (MiB) |
|---|---:|---:|
| ocamlopt | 9.4 [9.1–10.3] | 6.7 |
| ocamljc | 548.0 [497.2–577.2] | 119.8 |
| java | 96.9 [95.0–102.4] | 63.0 |
| scala 3 | 237.9 [235.5–279.7] | 82.5 |
| clojure | 708.6 [585.6–710.0] | 111.5 |
