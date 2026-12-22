| program | measures | ocamljc | java | scala 3 | clojure | ocamlopt | ocamljc ÷ java |
|---|---|---:|---:|---:|---:|---:|---:|
| fib | recursive calls | **1.9** | 2.9 | 2.3 | 2.5 | 2.6 | 0.67× |
| binarytrees | allocation, GC | **36.2** | 57.7 | 42.2 | 81.4 | 45.0 | 0.63× |
| nbody | float arithmetic, mutable records | 7.5 | 7.1 | **7.0** | 7.2 | 6.9 | 1.05× |
| spectralnorm | float arrays, small calls | 4.5 | **3.8** | 6.0 | 9.0 | 12.8 | 1.18× |
| fannkuch | int arrays | 144.4 | 142.2 | 142.8 | **141.0** | 226.6 | 1.02× |
| mapfunctor | persistent balanced-tree map | 84.1 | **30.1** | 215.6 | 158.5 | 74.4 | 2.79× |
| hashtbl | hash table with int keys | 36.9 | **21.7** | 28.9 | 73.8 | 46.0 | 1.70× |
| polylist | map/filter/fold over lists | 22.0 | **16.5** | 21.3 | 42.4 | 14.9 | 1.33× |
| knucleotide | byte strings and hash-table updates | 185.4 | **130.8** | 145.5 | 197.5 | 198.6 | 1.42× |
| boyer | symbolic term rewriting | **81.8** | 86.4 | 102.9 | 347.2 | 133.6 | 0.95× |
| parallelwordcount/1 | worker-local maps and merge | 10.2 | 3.4 | **2.0** | 3.9 | 10.2 | 3.00× |
| parallelwordcount/2 | worker-local maps and merge | 5.5 | 1.8 | **1.1** | 2.2 | 5.8 | 3.02× |
| parallelwordcount/4 | worker-local maps and merge | 5.7 | 2.0 | **1.0** | 1.5 | 3.0 | 2.86× |
| higherorder/known | function dispatch and closure allocation | 1.1 | 1.0 | **1.0** | 1.2 | 1.8 | 1.09× |
| higherorder/dynamic | function dispatch and closure allocation | 1.2 | 1.1 | **1.1** | 1.6 | 1.3 | 1.11× |
| higherorder/escaping | function dispatch and closure allocation | 4.5 | **3.7** | 3.8 | 3.9 | 3.9 | 1.20× |
| jsoncli | parse, filter, and aggregate JSON lines | 6.6 | 3.5 | **2.5** | 3.3 | 3.7 | 1.88× |

## JSON CLI, fresh process

| language | wall time (ms) | peak RSS (MiB) |
|---|---:|---:|
| ocamlopt | 8.6 [8.4–9.7] | 5.7 |
| ocamljc | 231.6 [231.0–234.1] | 173.7 |
| java | 53.8 [53.0–53.9] | 95.2 |
| scala 3 | 124.9 [124.8–125.8] | 124.0 |
| clojure | 307.2 [304.9–343.8] | 177.0 |
