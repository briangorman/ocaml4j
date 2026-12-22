# Benchmark suite: ocaml4j against ocamlrun

> [December 16 results](../../../backend/bench/results/2026-12-16/interpreter.txt). The earlier tuning rounds are preserved below.

Standard OCaml benchmark programs run on native code (ocamlopt), OCaml's bytecode interpreter
(ocamlrun) and ocaml4j (`bin/ocamlj`, the Truffle interpreter), with the same bytecode for
ocamlrun and ocamlj.

```sh
source env.sh
python3 tests/bench/suite/run.py [--iters 12] [--only nbody,boyer] [--compiler]
```

- `programs/`: `bdd`, `boyer`, `fib`, `hamming`, `nucleic`, `sieve`, `takc` and `taku` come from
  the OCaml 5.2.1 testsuite (`testsuite/tests/misc`, LGPL with the linking exception; drivers
  replaced). `binarytrees`, `fannkuch`, `knucleotide`, `mandelbrot`, `nbody` and `spectralnorm`
  are Benchmarks Game programs written for the suite. `sorting`, `printf` and `objects` cover
  sorting with closures, formatted output, and classes with exceptions.
- `bench.ml` runs a program's work N times in one process and prints each iteration's time.
  The runner checks that all three runtimes print the same result. It reports the steady state
  (the median of the last half of the iterations), ocamlj's first iteration, and the
  whole-process wall time.
- `--compiler` times a real, large program: ocamlc compiling `typing/typecore.ml` (7,000
  lines) in the toolchain built by `toolchain/bootstrap`.
- Every process runs under `scripts/capped.sh`.

## Results (2026-12-03)

GraalVM CE 25.0.2, OCaml 5.2.1, AMD Ryzen 9 9955HX, Linux. Times in ms, 12 iterations. "Before" is
the interpreter before this benchmark work. "Now" is with all three rounds of fixes below.

| program | ocamlopt | ocamlrun | ocamlj before | ocamlj now | now / ocamlrun | ocamlj 1st iter | process now / ocamlrun |
|---|---:|---:|---:|---:|---:|---:|---:|
| bdd | 89.2 | 1,114 | 1,359 | 1,365 | 1.23× | 2,382 | 1.33× |
| binarytrees | 53.2 | 237 | 261 | 254 | 1.07× | 828 | 1.49× |
| boyer | 130 | 431 | 1,546 | 1,449 | **3.36×** | 2,881 | 3.70× |
| fannkuch | 201 | 2,411 | 3,856 | 1,094 | 0.45× | 2,240 | 0.51× |
| fib | 2.4 | 11.4 | 20.5 | 6.7 | 0.59× | 182 | 5.73× |
| hamming | 34.2 | 110 | 259 | 140 | 1.27× | 847 | 2.46× |
| knucleotide | 225 | 516 | 1,268 | 738 | 1.43× | 2,739 | 1.90× |
| mandelbrot | 16.6 | 350 | 705 | 138 | 0.39× | 1,010 | 0.84× |
| nbody | 7.7 | 342 | 2,194 | 31.1 | 0.09× | 716 | 0.39× |
| nucleic | 19.0 | 350 | 533 | 169 | 0.48× | 1,393 | 1.07× |
| objects | 9.6 | 46.0 | 109 | 104 | **2.26×** | 1,161 | 5.82× |
| printf | 46.0 | 524 | 593 | 416 | 0.80× | 2,056 | 1.36× |
| sieve | 84.1 | 276 | 253 | 252 | 0.91× | 2,031 | 1.61× |
| sorting | 182 | 546 | 1,006 | 688 | 1.26× | 3,187 | 1.80× |
| spectralnorm | 15.7 | 176 | 486 | 49.8 | 0.28× | 883 | 0.97× |
| takc | 14.0 | 124 | 126 | 122 | 0.99× | 627 | 1.59× |
| taku | 13.9 | 158 | 210 | 201 | 1.28× | 737 | 1.77× |
| **geometric mean** | | | 1.82× | | **0.81×** | | **1.57×** (before 2.81×) |

ocamlj's steady state is now faster than ocamlrun on the geometric mean (0.81× after the third
round below; ocamlopt: 6× faster than ocamlj). It is well ahead on numeric loops (nbody 11×, mandelbrot 2.5×, fannkuch
2.2× faster than ocamlrun), and behind on exception-heavy, polymorphic-comparison, hashing
and object code.

**Compiler (cold code):** compiling typecore.ml takes 1.46 s on ocamlrun and 8.0 s on ocamlj
(17.1 s before the third round). This is the toolchain's real workload, and the largest gap.

## What was fixed

1. **Primitive intrinsics** (`runtime/.../PrimitiveNode.java`). Every `C_CALL` went through a
   `@TruffleBoundary`: an argument array, a method handle and a boxed result. Graal could not
   see through it, so every float operation allocated a `Double`. Float arithmetic and comparisons,
   array get/set, and polymorphic comparison of two ints are now compiled inline.
   `-Docamlj.intrinsics=false` turns this off. Effect: mandelbrot 680→230 ms, nucleic
   525→185 ms, nbody 2,210→1,510 ms.
2. **Slot-kind speculation** (`FunctionRootNode` load/store). Functions with loops kept values in
   untyped frame slots, so every load branched on the slot's run-time tag and every store on
   `instanceof Long`. `advance` in nbody (20 lines) compiled to 35,000 IR nodes and 240 KB of
   machine code, and escape analysis had to materialise every float. Each slot now speculates
   on its kind, read from the frame descriptor as a compilation constant: Long while it holds
   only ints, otherwise Object, with a deoptimisation on a mismatch. Effect: nbody 1,510→44 ms,
   fannkuch 2,670→1,100 ms. The M8 counting loop keeps its unboxed speed (3.2 ms).
   `-Docamlj.unboxedSlots=false` boxes every slot.

`mvn verify` and `tests/run-diff.sh` (36/36) pass with both.

### Second round: comparison, hashing, strings, method sends, calls

| program | before | after | / ocamlrun before → after |
|---|---:|---:|---:|
| knucleotide | 1,129 | 834 | 2.25× → 1.67× |
| sorting | 816 | 704 | 1.51× → 1.29× |
| bdd | 1,299 | 1,142 | 1.16× → 1.02× |
| hamming | 182 | 172 | 1.68× → 1.57× |
| binarytrees | 274 | 242 | 1.15× → 1.03× |
| fib | 9.3 | 6.3 | 0.81× → 0.55× |
| objects | 91 | 104 | 1.97× → 2.25× (noise: 99–113 ms between identical runs) |
| M8 fib / list / table / mutual | 22.8 / 8.4 / 12.4 / 7.1 | 15.0 / 5.3 / 7.8 / 5.8 | |
| **suite geometric mean** | | | **0.96× → 0.94×** |

3. **More intrinsics** (`PrimitiveNode`, now a table of small functions that the compiler inlines
   at each site): string comparison and equality (`Arrays.equals`/`compareUnsigned`, JDK
   intrinsics), polymorphic `=`, `<`, `compare`, ... on two ints, strings or floats, `caml_hash` of
   an int or a string (`HashPrims.hashScalar`, the generic function's result without its
   traversal), `caml_obj_tag`, and Int64 arithmetic. Partial ones (the common case only) are kept
   apart from total ones: a fallback path keeps the argument array alive for the boundary call, and
   cost fannkuch 25% while every intrinsic had one.
4. **Method caches** (`MethodLookupNode`): `GETPUBMET`/`GETDYNMET` cache, per site and for up to
   four classes, the position the method table's binary search found (keyed on the table's
   identity and the tag). Measured effect on objects: within noise, so the lookup was not its cost.
5. **One argument array per call** (`TailCall`, `ApplyNode`, `FunctionRootNode`): a call's Truffle
   arguments are `[closure, arg1, ..., argN]`, built by the caller, where every call allocated
   the OCaml argument array and Truffle's `{closure, args}` array.
6. **Direct tail calls, measured and left off** (`-Docamlj.directTailCalls=N`). APPTERM to
   another function calls it directly (so compilations can inline it) while a per-stack budget of
   N frames lasts; then the TailCall goes up to the nearest non-tail call, whose trampoline
   restarts with the full budget. Such frames are invisible to backtraces, `Printexc.get_callstack`
   and captured continuations, as on ocamlrun. With N = 64, mutual recursion is about 10%
   faster, but the compiler is 20% slower (every APPTERM becomes a call site that compilations
   inline: larger units, more JIT time) and boyer 40% (exceptions unwind through more frames).

### Third round: an interpreter for uncompiled code, JIT policy

| | before | after |
|---|---:|---:|
| compile typecore.ml (ocamlrun: 1.46 s) | 17.3 s | **8.0 s** |
| the same, JIT compilation off | 15.2 s | 8.5 s |
| `ocamlc -version` (start-up; ocamlrun: 0.03 s) | 0.95 s | 0.52 s |
| suite steady state / ocamlrun (geometric mean) | 0.94× | **0.81×** |
| suite whole process / ocamlrun | 1.71× | 1.57× |
| spectralnorm / ocamlrun | 1.30× | 0.28× |

Measured on the compile (578 million instructions, 48 million calls, 1.6 million raises), with JFR's
CPU-time sampler (`jdk.CPUTimeSample`, which also sees time inside the JVM; the ordinary sampler
saw only two thirds of the run):

7. **A loop for uncompiled calls** (`FunctionRootNode.interpret`). The partially evaluated loop keeps
   all state in frame slots, which compiled code keeps in registers but the interpreter reads and
   writes through tag checks on every instruction. The new loop keeps the accumulator, environment
   and extra arguments in Java locals and the operand stack in an `Object[]`; `inInterpreter()`
   selects it, so compilations never see it. Functions with loops keep the frame-based loop (their
   slots speculate on kinds that only it records, and OSR starts from the frame); effect
   instructions and direct tail calls continue the call there after copying the state into the
   frame, as do backtraces and captured continuations, which read the frame.
   `-Docamlj.plainInterpreter=false` turns it off. 15.2 → 11.9 s.
8. **Raises returned as values.** A raise cost about 1 µs and each frame it crossed about 400 ns
   (several JVM throws per OCaml frame: the loop's handler, `execute`'s `finally`, Truffle's call
   node). Between frames of the new loop an exception that is not handled now comes back as the
   call's result (`CallDepth.raiseByValue`, `ApplyNode.executeInterpreted`); compiled callers turn
   it back into a throw. 11.9 → 11.1 s.
9. **Function analysis allocated an array the size of the whole program per function**
   (`FunctionAnalysis`): for the compiler, millions of entries zeroed on every function's first
   call. A window that grows around the function: 11.1 → 9.0 s, and start-up 0.95 → 0.58 s.
   Frames also lost 8 spare slots (a margin that hid an off-by-one for `CLOSURE`/`CLOSUREREC`).
10. **JIT policy** (`launcher/.../Main.engineDefaults`): one compilation tier and two compiler
    threads, unless set with `-Dpolyglot.engine.*`. First-tier compilations (no inlining, frame
    accesses kept) ran slower than the new loop, so the default policy made the compile slower than
    no JIT at all (12.5 s against 9.0 s), and a function with a hot loop called only a few times
    never left the first tier (spectralnorm 5× slower after a few iterations). One tier: 8.0 s.

Also fixed: the float intrinsics of the first round did not count their results for
`Gc.minor_words` (`regression/pr7798` in the OCaml testsuite).

What is left in the compile, by CPU time: the loop itself, about 8 ns per instruction against 3.6 on
a predictable loop (a Java `switch` has one indirect jump for all instructions, where ocamlrun's
threaded code has one per instruction, so it mispredicts more); frame allocation (10%, every call
still gets a Truffle frame); argument and return-type profiling (4%); indirect-call target lookup
(3%); GC pauses (0.6 s); start-up (0.5 s).

## Findings from the December 3 interpreter profiles

These figures describe the Truffle interpreter at the time of the profiles.

- Cold compiler execution took 5.5× ocamlrun’s time. First iterations of the suite took 2–10× steady-state time.
- Boyer took 3.4× ocamlrun’s time. Truffle stack-trace lookups across compiled frames accounted for 11% of Boyer. Uncompiled frames already propagated exceptions without throwing.
- Structural comparison and hashing of blocks still crossed the Truffle boundary, unlike the specialized integer, string and float paths.
- Objects took 2.25× ocamlrun’s time. The method cache produced no measurable gain. The profiles left object creation and exceptions in `find_first` unresolved.
- Mutual recursion took about 10 ns per step vs 2.7 ns on ocamlrun even with five levels of inlining. Direct tail calls recovered only 10%. Entry checks, argument copying and exception handling remained possible contributors.
