# Project build time, 2026-12-19

A clean build (`ocamlj build`, no dune `_build`, an empty compile cache; Maven, opam and the
compiled standard library already in place) of `examples/javafx-calculator` on a copy in
/dev/shm: 47 units to compile, 37 of them generated JavaFX bindings, and 421 `-I` directories
(every installed library's interfaces in the ocamlj-compat switch). 8 cores. `clean.sh` runs
it with `OCAMLJ_TRACE=1`, which now also times the tool's compile steps.

| | Build | ocamljc step |
|---|---:|---:|
| Before (5f17811 + a73ef4b's compiler) | 5.23 s | 3.21 s |
| Load path kept between units, one process (`OCAMLJ_JOBS=1`) | 4.00 s | 2.32 s |
| ... and units compiled in parallel (default) | 2.50 s | 0.81 s |

`clean-builds.txt` has the three runs of each of the last two rows. The rest of the build is
dune (about 0.7 s), resolving dependencies and bindings (0.8 s), and linking (0.1 s).

## Where the ocamljc step went

Replaying the batch (`replay.sh`, 3.3 s) with timers: `Compmisc.init_path`, run twice per
unit, read all 421 directories each time: 1.5 s. Listing the units of the load path for each
unit (`visible_units`) another 0.2 s, and `owner_of`, which scanned that list per symbol,
0.35 s. ocamljc now keeps each directory's listing for the run (the output directory, which
gains each unit's .cmi and .cmx, is read again), and finds a symbol's unit by looking its
prefixes up in a table. Output is identical: 3.32 → 2.37 s for the batch.

## Parallel units

`ocamljc -print-imports` lists each .cmt's imports (87 ms for the 47). The tool puts a unit
after the units of the batch it imports, and shares each level among `OCAMLJ_JOBS` (default:
one per processor) ocamljc processes by .cmt size. Here the levels are 3, 37, 3, 1, 1, 1, 1
units: the chain of the calculator's own modules is sequential. A process costs about 45 ms
before its first unit (`per-unit-ms.txt`, one process per unit).

A unit's classes do not depend on which other units a process compiled with it, beyond the
numbering of labels and the order constants are initialised in (`oneby.sh` against
`replay.sh`, compared after renumbering): the cache already mixes units compiled in different
batches.

## Found on the way

The record layout classes (`TRec1_...`, since bb4f0aa) were left in the tool's staging
directory, so a project whose code makes typed records failed with NoClassDefFoundError
(javafx-calculator's tests, the UI test as a hang). Each unit's cache directory now holds the
layouts its `.layouts` file lists.
