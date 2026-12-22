# OCaml test suite baseline

Test layer 2: `ocaml/testsuite` at tag 5.5.2 (the release tarball from
caml.inria.fr: since 5.4, git archives leave out `testsuite/tests`), run with
`mvn verify -Ptestsuite`. The oracle is `ocamlrun`: a test passes when ocamlj
produces the same combined output and exit status for the same bytecode.

## Result (2026-12-08): OCaml 5.5.2

**416 of 444 tests that run pass (93.7%); 416 of 427 (97.4%) without `statmemprof`.** Of the
suite's 1,512 tests, 820 do not apply to ocamlj (as below); 692 apply, and 248 of those are
skipped because the runner cannot build them.

The 28 failures: the 17 `statmemprof` tests that run (`Gc.Memprof` returned in OCaml 5.3;
ocamlj does not support it, since the JVM does not expose sampled allocations), and the same 11
as on 5.2.1 (below).

Fixed for 5.5.2, found by tests that 5.5's suite added:

- `misc/gctweaks`: `Sys.runtime_parameters` lists the GC tweaks (`Gc.Tweak`) that differ from
  their defaults, as `Xname=value`.
- `parallel/max_domains1`: `OCAMLRUNPARAM`'s `d` limits the number of domains;
  `Domain.spawn` beyond it fails as on ocamlrun.
- `lib-str/t01`: after a partial match, a group whose end precedes its start is unmatched
  (`Not_found`), the fix for OSEC-2026-21 in `strstubs.c`.
- `lib-bigarray/reshape_overflow`: `Bigarray.reshape` detects overflowing dimensions.
- `lib-marshal/fuzzy`: corrupted marshalled data fails with `Failure` (bounds and shapes are
  checked, and allocations are bounded by the input left) instead of a JVM exception.
- `unicode/見.ml`: the runner decodes file names in a test's header as UTF-8.

## Result (2026-12-02, OCaml 5.2.1): GC, master lock, objects

**373 of 384 tests that run pass (97.1%).** Of the suite's 1,359 tests, **746 do not apply to
ocamlj** and are reported as `NA`, outside the totals. They test the compiler, typechecker,
toplevel or tools (expect tests, toplevel scripts, ocamldoc, ocamldebug, ocamllex/ocamlyacc),
are compile-only or expect a compilation error, run native code only, need another configuration
(Windows, flambda, 32-bit, non-flat float arrays, other architectures), or test OCaml's minor
heap (`lazy/minor_major_force`). ocamlj runs the bytecode the stock compiler produces, so these
say nothing about it.

613 apply: 384 run and 229 are skipped because the runner cannot build them yet (132 custom
build steps, 36 with C stub modules, 30 needing libraries such as runtime_events,
compiler-libs or dynlink, 31 with header items the runner does not handle).

Fixes since December 1 include the following.

- **Weak pointers and ephemerons:** `weak-ephe-final/ephetest2`. `Gc.full_major` waits until
  dead weak pointers are cleared and `Gc.finalise_last` functions have run; ephemeron data is
  held by its keys.
- **Systhreads master lock:** `lib-systhreads/testyield`, `lib-threads/{swapchan, tls}`.
  `tls` prints in an order ocamlrun varies from run to run; the runner accepts output equal to
  the test's upstream `.reference` file.
- **Objects:** `runtime-objects/Tests` (fresh `Oo.id` for unmarshalled objects,
  `Marshal.Closures`).

The 11 failures: 4 `fork` tests (not supported on the JVM); 5 that need `Gc.finalise` or
`Gc.create_alarm`, which are accepted but never run, since passing the dead value back would
need Java finalization (`callback/test_finaliser_gc`, `callback/test_gc_alarm`, `lib-sys/opaque`,
`weak-ephe-final/{finaliser2, finaliser_handover}`); `ephetest` test 7 (an ephemeron reachable
only from its own data stays alive); and `weaklifetime` (counted major collections include G1
young collections, which do not clear weak pointers to old values).
`weak-ephe-final/ephetest3` (hashtable statistics depend on when the JVM collects) and
`lib-domain/DLS_thread_safety` are marked flaky.

## Result (2026-12-01)

**366 of 385 runnable tests pass (95.1%).** The runner compares OCaml 5.2.1
bytecode against `ocamlrun` and starts each runtime with its own copy of the test
fixtures. Of the 1,359 upstream tests, 974 are outside the current runner's scope.

| Upstream group | JDK continuation | Frame replay |
|---|---:|---:|
| Effects | 22/22 | 22/22 |
| Parallel | 22/22 | 22/22 |

Both backends also passed the Eio 1.6 mock-scheduler smoke and the virtual-thread
H2 test. The H2 test gives the scheduler one carrier and uses a second virtual
thread to release the first from inside a JDBC statement.

The [expected failures](expected-failures.txt) cover the remaining weak/ephemeron
and finalizer behavior, systhread scheduling and domain-local storage races,
`fork`, lazy sharing, and Marshal of objects with closures.

## Baseline (2026-12-01)

**228 of 333 runnable tests pass (68.5%)** at first run; 231 (69.4%) after exception backtraces;
**272 (81.7%)** after Bigarray, Marshal output, Digest, weak arrays/ephemerons and smaller fixes;
**329 of 385 (85.5%)** after Str, Unix, threads and Domain.spawn, which also brought 52 more tests into the runnable set. 1,026 of the suite's 1,359 tests
are skipped by the runner. Most are not runtime tests at all:

| Skip reason | Tests |
|---|---|
| expect tests, toplevel scripts and toplevel tests (test the compiler/toplevel, not the runtime) | 517 |
| compile-only tests and tests of compilation errors | 131 |
| need a library we do not provide yet (`unix` 38, `systhreads` 34, `runtime_events` 19, `ocamlcommon` 9, ...) | 105 |
| custom ocamltest build steps the runner does not emulate | ~200 |
| native-only or a configuration we do not have (flambda, no-flat-float-array, ...) | ~60 |

## Failures by area in the original baseline

| Area | Failing tests |
|---|---|
| Bigarray (`caml_ba_*`) | 28 |
| `Domain.spawn` (parallel/, lib-format domains, ...) | 21 |
| Effects (`caml_alloc_stack`, effect instructions) | 22 |
| Weak arrays, ephemerons, finalisers, GC control (weak-ephe-final/, callback/, gc tests) | ~20 |
| Lazy (lazy/) | 6 |
| Marshal output (`caml_output_value*`) | 4 |
| Digest/MD5 | 2 |
| ~~Exception backtraces (backtrace/)~~ | ~~3~~ fixed |
| Scanf, Printf/Format corner cases, `Obj` (with_tag, new_obj, reachable_words), misc | ~15 |

The exact list is in `expected-failures.txt`; the per-directory summary follows.

```
directory                          pass   fail   skip   pass%
array-functions                       1      0      0    100%
asmcomp                               3      1     16     75%
backtrace                            11      4     10     73%
basic                                32      1      5     97%
basic-float                           5      0      0    100%
basic-io                              1      0      0    100%
basic-io-2                            0      1      0      0%
basic-modules                         3      0      2    100%
basic-more                           21      0      0    100%
basic-multdef                         1      0      0    100%
basic-private                         1      0      0    100%
callback                              0      2     13      0%
compaction                            1      1      0     50%
effects                               0     22      2      0%
exotic-syntax                         1      0      0    100%
extension-constructor                 1      0      0    100%
flambda                               1      0      4    100%
float-unboxing                        1      0      1    100%
fma                                   1      0      0    100%
generalized-open                      1      0      7    100%
lazy                                  2      7      0     22%
letrec-compilation                   19      1      0     95%
lexing                                1      0      3    100%
lib-arg                               1      0      2    100%
lib-atomic                            1      0      0    100%
lib-bigarray                          0      6      0      0%
lib-bool                              1      0      0    100%
lib-buffer                            1      0      0    100%
lib-bytes                             2      0      0    100%
lib-bytes-utf                         1      0      0    100%
lib-channels                          5      2      2     71%
lib-digest                            0      2      1      0%
lib-dynarray                          1      1      0     50%
lib-filename                          3      1      1     75%
lib-float                             1      0      0    100%
lib-floatarray                        0      1      0      0%
lib-format                            5      4      0     56%
lib-fun                               1      0      0    100%
lib-hashtbl                           1      2      0     33%
lib-int                               1      0      0    100%
lib-int64                             2      0      0    100%
lib-list                              1      0      0    100%
lib-marshal                           0      2      3      0%
lib-obj                               0      4      0      0%
lib-option                            1      0      0    100%
lib-printf                            2      1      0     67%
lib-queue                             1      0      0    100%
lib-random                            0      5      1      0%
lib-result                            1      0      0    100%
lib-scanf                             0      1      0      0%
lib-seq                               1      0      0    100%
lib-set                               0      2      0      0%
lib-stack                             1      0      0    100%
lib-stdlabels                         1      0      0    100%
lib-string                            2      0      0    100%
lib-sync                              2      1      0     67%
lib-sys                               2      1      0     67%
lib-uchar                             1      0      0    100%
local-functions                       3      0      0    100%
match-exception                       8      0      0    100%
misc                                 10      2      2     83%
misc-kb                               1      0      0    100%
misc-unsafe                           4      0      0    100%
parallel                              2     10     13     17%
parsing                               1      0     23    100%
ppx-attributes                        1      0      1    100%
prim-bigstring                        1      1      0     50%
prim-bswap                            1      0      0    100%
prim-revapply                         2      0      0    100%
raise-counts                          1      0      0    100%
regression                           11      4      5     73%
runtime-objects                       0      1      0      0%
shapes                                1      0     12    100%
syntactic-arity                       1      0      5    100%
tmc                                   6      0      5    100%
tool-dumpobj                          1      0      0    100%
tool-ocamltest                        4      0      0    100%
translprim                            3      0      4    100%
typing-fstclassmod                    1      0      3    100%
typing-labels                         3      0      0    100%
typing-multifile                      2      0      2    100%
typing-polyvariants-bugs              1      0     10    100%
typing-recmod                         1      0     23    100%
typing-shadowing-of-pervasives-submodules      1      0      1    100%
typing-warnings                       1      0     22    100%
warnings                              3      0     26    100%
weak-ephe-final                       2     11      0     15%
TOTAL                               228    105   1026   68.5%
(pass% is of the tests run; 333 of 1359 tests run, 1026 skipped)
```
