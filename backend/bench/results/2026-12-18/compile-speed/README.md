# Compile speed, 2026-12-18

Compiling AWFY (18 files, 113 KB of source) with ocamljc, the direct emitter, one core, best of 7.
Output was byte-identical before and after.

| Path | Before | After | ocamlopt -c | ocamlc -c |
|---|---:|---:|---:|---:|
| from .ml | 0.261 s | 0.215 s (−18%) | 0.213 s | 0.107 s |
| from .cmt (the project tool's path) | 0.268 s | 0.184 s (−31%) | 0.227 s | |

Building the standard library (jstd.sh): 3.69 → 3.52 s; most of that is outside ocamljc.

## Where the time went (manual timers, 277 ms CPU before the changes)

- Front end (parse, type, translate; or from .cmt: read 5 ms, environment rebuild 19 ms,
  includemod 7 ms): about 86 ms.
- jvm_java.compile, which tokenizes, parses and assembles the generated Java text: 69 ms
  (tokenize 30, parse 8, members 30).
- Generating that text (compile_function) 26 ms, analyse_calls 11, infer_ints 9, the Lambda
  passes together about 7.
- owner_of (which unit a symbol belongs to) scanned every visible unit per call: 24 ms with
  84 units visible, growing with the load path.
- 62 M words allocated, 48 major collections.

## Changes

1. The tokenizer matches operators by character and shares one-character strings, instead of
   taking substrings and searching lists of operators (tokenize 30 → 16 ms).
2. owner_of caches its answers for the current set of visible units.
3. A 32 MB minor heap (4 M words) unless OCAMLRUNPARAM is set: −12% on the .cmt path; larger
   heaps did not help.

Not done: compiling a project's units in parallel in the project tool (Compiled.java compiles
them one after another), and emitting bytecode without the Java-text round trip (a rewrite).
