| program | measures | ocamljc | java | scala 3 | clojure | ocamlopt | ocamljc ÷ java |
|---|---|---:|---:|---:|---:|---:|---:|
| fib | recursive calls | **1.7** | 3.0 | 2.7 | 2.3 | 2.5 | 0.56× |
| binarytrees | allocation, GC | **48.7** | 61.0 | 49.1 | 106.8 | 57.5 | 0.80× |
| nbody | float arithmetic, mutable records | 9.0 | **8.5** | 9.1 | 10.9 | 7.6 | 1.06× |
| spectralnorm | float arrays, small calls | 6.2 | **6.0** | 6.7 | 14.2 | 15.8 | 1.03× |
| fannkuch | int arrays | 177.8 | 178.0 | **165.7** | 174.8 | 210.3 | 1.00× |
| mapfunctor | persistent balanced-tree map | 171.8 | **37.6** | 196.9 | 207.6 | 151.9 | 4.56× |
| hashtbl | hash table with int keys | 70.0 | **40.7** | 66.5 | 127.5 | 64.1 | 1.72× |
| polylist | map/filter/fold over lists | **23.8** | 30.3 | 28.1 | 62.0 | 13.7 | 0.78× |
| knucleotide | byte strings and hash-table updates | 330.8 | **207.7** | 299.5 | 292.8 | 327.7 | 1.59× |
| boyer | symbolic term rewriting | 111.6 | 93.2 | **86.2** | 389.5 | 157.7 | 1.20× |
| parallelwordcount/1 | worker-local maps and merge | 9.9 | 4.4 | **2.3** | 3.9 | 13.0 | 2.25× |
| parallelwordcount/2 | worker-local maps and merge | 5.8 | 2.0 | **1.4** | 2.4 | 7.5 | 2.88× |
| parallelwordcount/4 | worker-local maps and merge | 6.1 | 2.6 | **1.6** | 1.8 | 7.8 | 2.36× |
| higherorder/known | function dispatch and closure allocation | 0.9 | 0.8 | 0.9 | **0.8** | 1.1 | 1.05× |
| higherorder/dynamic | function dispatch and closure allocation | 1.0 | 0.9 | **0.8** | 1.2 | 1.1 | 1.12× |
| higherorder/escaping | function dispatch and closure allocation | 3.6 | 3.1 | 3.3 | **3.0** | 2.9 | 1.17× |
| jsoncli | parse, filter, and aggregate JSON lines | 10.7 | 3.6 | 3.3 | **3.0** | 3.2 | 2.94× |

## JSON CLI, fresh process

| language | wall time (ms) | peak RSS (MiB) |
|---|---:|---:|
| ocamlopt | 8.0 [7.5–8.2] | 6.7 |
| ocamljc | 475.0 [446.7–619.4] | 176.7 |
| java | 109.7 [91.9–161.5] | 107.9 |
| scala 3 | 296.5 [237.3–357.9] | 135.9 |
| clojure | 571.6 [561.5–708.9] | 174.9 |
