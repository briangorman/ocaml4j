| program | measures | ocamljc | java | scala 3 | clojure | ocamlopt | ocamljc ÷ java |
|---|---|---:|---:|---:|---:|---:|---:|
| fib | recursive calls | **1.7** | 2.7 | 2.5 | 2.2 | 2.6 | 0.61× |
| binarytrees | allocation, GC | **34.4** | 51.6 | 39.7 | 81.4 | 53.9 | 0.67× |
| nbody | float arithmetic, mutable records | **8.3** | 8.3 | 8.3 | 9.0 | 7.7 | 1.00× |
| spectralnorm | float arrays, small calls | 5.6 | **5.4** | 5.4 | 8.6 | 15.6 | 1.04× |
| fannkuch | int arrays | 169.8 | **161.6** | 172.7 | 165.6 | 201.5 | 1.05× |
| mapfunctor | persistent balanced-tree map | 80.1 | **26.2** | 129.9 | 150.1 | 78.5 | 3.06× |
| hashtbl | hash table with int keys | 36.7 | **27.9** | 44.3 | 82.4 | 50.8 | 1.31× |
| polylist | map/filter/fold over lists | 18.2 | **16.9** | 19.7 | 53.2 | 13.0 | 1.08× |
| knucleotide | byte strings and hash-table updates | 217.7 | **147.1** | 167.0 | 173.0 | 215.4 | 1.48× |
| boyer | symbolic term rewriting | 82.0 | **79.4** | 82.7 | 315.8 | 142.6 | 1.03× |
| parallelwordcount/1 | worker-local maps and merge | 10.1 | 4.3 | **2.4** | 4.5 | 13.0 | 2.34× |
| parallelwordcount/2 | worker-local maps and merge | 5.5 | 2.2 | **1.4** | 2.3 | 7.5 | 2.52× |
| parallelwordcount/4 | worker-local maps and merge | 3.6 | 1.4 | **1.2** | 1.9 | 4.2 | 2.61× |
| higherorder/known | function dispatch and closure allocation | 0.8 | **0.8** | 0.8 | 0.9 | 1.0 | 1.02× |
| higherorder/dynamic | function dispatch and closure allocation | 0.9 | 0.8 | **0.8** | 1.1 | 1.1 | 1.10× |
| higherorder/escaping | function dispatch and closure allocation | 3.3 | **2.8** | 3.2 | 2.8 | 2.8 | 1.15× |
| jsoncli | parse, filter, and aggregate JSON lines | 3.4 | 2.2 | **1.3** | 2.3 | 3.0 | 1.60× |
