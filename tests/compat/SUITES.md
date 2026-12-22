# Upstream opam test suites on ocaml4j

Results from 2026-12-01 using the `ocamlj-compat` switch with OCaml 5.2.1.
Run `tests/compat/suites.sh` for all packages or pass package names to rerun a subset.
The switch needs the compatibility packages and their upstream test dependencies.
The runner prints the path to each log and compiles test executables as bytecode.
The upstream C stubs are compiled unchanged.

| Package | Version | Result |
|---|---|---|
| base | v0.17.3 | Same results as `ocamlrun`: 1874 inline tests (1 fails on both) and 58 expect-test files identical. 4 test modules need unpublished libraries and are left out |
| core | v0.17.2 | Same results as `ocamlrun`: 2896 inline tests (8 allocation tests fail on both) and 48 expect-test files identical. 12 test modules need unpublished libraries and are left out |
| js_of_ocaml-compiler | 6.4.1 | Same output as `ocamlrun`: `tests/compat/jsoo.sh` builds the compiler from source as bytecode and the JavaScript it writes is byte-for-byte identical for a CPS-effects program, a `js_of_ocaml`/ppx program, source maps, `build-runtime`, `stdlib.cma` and (`--self`) js_of_ocaml compiling itself (5.2 MB of JS); node runs the programs |
| angstrom | 0.16.1 | Pass, 44 tests |
| bigstringaf | 0.10.0 | Pass, 19 tests |
| camlzip | 1.14 | Pass, zlib plus all standard ZIP and gzip checks |
| cstruct | 6.3.0 | Pass, library and parsing suites, plus the upstream fuzz compile check |
| ctypes-foreign | 0.24.0 | Fail. Threads (C-thread callbacks, runtime lock release) and the Lwt Unix tests pass; finalisers, root lifetime, Bigarray lifetimes and one stub callback test fail, and `test_structs` aborts in `ctypes_memcpy` |
| digestif | 1.4.1 | Pass, 695 tests for the C backend, plus conversion checks |
| num | 1.6 | Pass, including the native custom block Marshal tests |
| pcre2 | 8.0.4 | Pass, 15 tests |
| sqlite3 | 5.4.2 | Pass, 12 tests. Each upstream threading case runs in a separate JVM process |
| uri | 4.4.0 | Pass, including URI and URI S-expression tests |
| zarith | 1.14 | Pass, including exhaustive extraction, rounding, and 32-bit and 64-bit Marshal fixtures |

The [smoke table](COMPATIBILITY.md) includes a passing ctypes-foreign smoke program
that exercises libffi callbacks. The broader ctypes-foreign suite (rerun 2026-12-02) also
exercises OCaml finalisers (`Gc.finalise` never runs on ocamlj) and shared Bigarray
lifetimes, which still fail. Callbacks from C-created threads, `release_runtime_lock` and the
`dlllwt_unix_stubs.so` tests pass.

Base and Core ship their inline tests without a runner, and no run is all green even on
`ocamlrun` (allocation tests and expectations written for native code). `suites.sh` builds
their test libraries with a plain bytecode runner, runs it on `ocamlrun` and on ocamlj, and
requires the same failing tests and the same expect-test corrections.

dune is not run on ocamlj: it needs its own C stubs (process spawning, file watching) and is
used natively as the build tool for all of the above.
