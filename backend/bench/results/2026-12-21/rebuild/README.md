# Rebuild time, 2026-12-21

`examples/javafx-calculator` on a copy in /dev/shm, as in `../../2026-12-19/project-build`: 47 units,
421 `-I` directories, 8 cores. `rebuild.sh` builds it clean, then three times each: a build with
nothing changed, after a change to the body of `lib/calc/lexer.ml` (the first of the calculator's
chain of seven modules) and after one to `src/main.ml` (the last). `OCAMLJ_TRACE=1` times the steps.
The lexer.ml edit appends `let () = ignore N`: Lexer's interface stays the same, and its .cmx
is the same for every N (the first such edit changes it, once: 1.15 s).

| | No change | Edit main.ml | Edit lexer.ml | Clean |
|---|---:|---:|---:|---:|
| Before (e37f4f1) | 0.83 s | 1.08 s | 1.49 s | 2.54 s |
| Fixed costs cut (16e0727) | 0.57 s | 0.75 s | 1.17 s | 2.22 s |
| And early cutoff | 0.57 s | 0.75 s | 0.76 s | 2.20 s |

`cascade.sh` edits a string in lexer.ml to one of a new length. lexer.ml has no .mli, so its
.cmi (which records positions) changes, dune retypes the six modules that import it and all
seven are compiled again: 1.36 s before the early cutoff and after.

## Where a build with nothing to compile went (before)

| Step | ms |
|---|---:|
| JVM start, reading the project | 110 |
| Maven: the locked jars, through the resolver | 240 |
| Bindings: scanning the sources for Java classes, the cache check | 125 |
| dune (nothing to do) | 47 |
| The compiled standard library: `backend/jstd.sh` checks it is current | 80 |
| Finding the units' .cmt files: walks of the switch (32,000 files) | 110 |
| The compile cache's keys | 30 |

Editing main.ml added ocamljc (56 ms for the unit and the link) and the walk of the switch's
`lib` for the interface directories (46 ms); editing lexer.ml recompiled all seven modules of the
chain (470 ms), though the six that follow it came out identical.

## Changes

1. Class data sharing for the tool's JVM, as `bin/ocamlj` already did for programs: −150 ms.
2. Locked Maven artifacts are taken from the local repository, checked against the lockfile's
   checksums, without starting the resolver (which is still used when one is missing or
   differs): 240 → 50 ms.
3. One walk of the switch's `lib` per compile, shared by the .cmt search and the interface
   directories; opam's kept build directories are searched only for units found nowhere else
   (they are there for packages installed without .cmt files).
4. Early cutoff. A unit's cache directory was named by its typed tree and the directory names of
   the units it imports, so an edit recompiled every module that imports the edited one, though
   they came out identical. It is now named by the imported units' .cmi and .cmx files, which is
   all ocamljc reads of them. The tool compiles in rounds: the units whose imports all have their
   directories, in parallel, then the cache is checked again. The clean build's rounds are the
   levels the tool compiled in before.

Tried and dropped: skipping `_build` in the bindings' source scan (it has 475 files) and
memoising the JDK's package listing for its class lookups; neither moved the bindings step,
whose time is the regular expressions and lookups on a cold JVM.

## Not done

- `backend/jstd.sh` (50 ms, mostly Python's start and hashing ocamljc.exe) runs in a source
  checkout only; installed SDKs skip it.
- The bindings' source scan (about 115 ms), the walk of the switch's `lib` when a unit is not
  under the executable's directory (55 ms) and hashing the locked jars (part of Maven's 50 ms)
  could each be cached between builds, for a few tens of milliseconds each.
