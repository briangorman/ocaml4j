# Bootstrapping OCaml from source with ocaml4j

`bootstrap.sh` builds OCaml 5.5.2 (compiler, standard library, tools, toplevel, libraries and
ocamldoc) from the official source distribution, on the JVM. It starts from the bytecode
bootstrap compiler that the distribution itself ships (`boot/ocamlc`) and runs every step on
ocaml4j. It needs no native OCaml and no opam: a JDK, `make`, `sh` and, for the stub
libraries of `unix`, `str`, `threads` and `runtime_events` (see step 3), a C compiler.

```sh
./dev.sh build                       # ocaml4j itself
ocamlj toolchain bootstrap           # = toolchain/bootstrap/bootstrap.sh; about 25 min
ocamlj toolchain check               # uses the installed toolchain (about 1 min)
export PATH=$PWD/toolchain/target/ocaml-5.5.2/bin:$PATH
ocamlc hello.ml -o hello && ./hello  # compiled and run on the JVM
```

The result is installed in `toolchain/target/ocaml-5.5.2` (`--prefix`): `ocamlc`, `ocaml`,
`ocamldep`, `ocamllex`, `ocamlyacc`, `ocamlobjinfo`, `ocamlmklib`, `ocamlcp`, `ocamlprof`,
`ocamlmktop`, `ocamlcmt`, `ocamldoc`, `ocamlrun`, and `lib/ocaml` with the standard library,
compiler-libs, unix, str, threads, dynlink and runtime_events.

## How it works

1. **Source.** The release tarball, checked against its sha256: taken from opam's download cache
   if present, otherwise downloaded from GitHub (or `--source`).
2. **Configuration without configure.** `configure` needs a C compiler. Its output for a
   bytecode-only build (`--disable-native-compiler --disable-debugger --disable-ocamltest
   --without-zstd`) is checked in under `ocaml-5.5.2/config/`, with the install prefix as
   `/@OCAMLJ_PREFIX@` and the source directory (which OCaml 5.4+ records for build-path
   mapping) as `/@OCAMLJ_BUILD@`, and copied over the source; the files configure links
   (`unix.ml`, dynlink's `cmo`/`cmxs` format and platform interfaces) are copied.
   `capture-config.sh` regenerates the configuration.
3. **The build runs on the JVM.** `boot/ocamlrun`, the Makefile's runtime, is a script that runs
   bytecode on `bin/ocamlj` (capped, one JIT compiler thread, `-Docamlj.zstd=false`). The
   Makefile targets are upstream's (`coldstart`, `ocamlc`, `lex-all`, `tools-all`, `library`,
   `ocaml`, `dynlink-all` and the other libraries, `ocamldoc`, `othertools`, `install`), with
   `make -o` for the C runtime, which is not built: ocaml4j is the runtime and implements its
   primitives, and those of the four libraries. Those libraries' stub libraries
   (`dllunixbyt-HOST-ID.so`, ...) are still built with the system C compiler and installed:
   `ocamlc` opens them when it links a program that uses the library, to check that its
   primitives exist, although ocaml4j never loads them. `stdlib/runtime-launch-info`, which
   upstream builds with a C compiler (the runtime ID, then the native launcher stub of
   `-launch-method exe`), is written with the runtime ID alone: executables start with a `sh`
   launcher in this configuration.
4. **ocamlyacc as WebAssembly.** The distribution ships `ocamllex`'s parser as a grammar, so the
   build needs `ocamlyacc`, a C program. `ocaml-5.5.2/ocamlyacc.wasm` is the distribution's
   `yacc/*.c` compiled to a WASI command (with `ocamlyacc/wasi_main.c`: the working directory
   from `$PWD`, and `mkstemp`, which wasi-libc lacks). `ocamlj --wasi MODULE ARGS` runs it on
   GraalWasm. Its output is byte-identical to the native `ocamlyacc`. `capture-config.sh`
   rebuilds it from the release tarball (clang with the wasm32 target and wasi-libc); the
   result is byte-identical to the checked-in file (checked 2026-12-13, Ubuntu clang 18.1.3).
5. **Install.** Upstream `make install` without the C runtime's files, then `install-launchers.sh`
   writes `bin/ocamlrun` (runs bytecode with `ocamlj`), the names under which OCaml 5.4+
   executables' `sh` launchers look for it next to the compiler (`ocamlrun-ID` and
   `TARGET-ocamlrun-ID`), so that the tools and the programs they build run on the JVM, and
   `bin/ocamlyacc` (runs `libexec/ocamlyacc.wasm`).

`--fixpoint` adds upstream's `make bootstrap` check: the new compiler becomes the bootstrap
compiler, rebuilds itself twice, and the last two compilers must be identical (it is: "Fixpoint
reached"; about an hour on the JVM).

## Verification

- `compare-native.sh` (needs a C compiler) builds the same source and configuration natively,
  at the same path, and compares: every `.cmi`, `.cmo`, `.cma`, `.cmt` and `.cmti` and every
  executable (`ocamlc`, `ocaml`, `ocamllex`, `ocamldep`, `ocamldoc`, ...), 1,794 files, is
  byte-identical to the native build.
- `check.sh` uses the installed toolchain: ocamlyacc and ocamllex generate a calculator's parser
  and lexer, ocamldep and ocamlc build it with `str`, it runs through its `#!` line, the toplevel
  runs a script, ocamldoc writes HTML.

## Limits

- **Speed.** Each tool invocation is a JVM that runs the compiler's bytecode mostly cold: compiling
  one module takes about 5 s (native ocamlrun: well under a second), and the bootstrap takes about
  25 minutes where the native build takes a little over a minute. A JVM kept warm across compilations
  only brings a compile from 6.4 to 4.3 s, so the cost is the interpreter on cold code, not JVM
  start-up.
- **Not built:** the native-code compiler (`ocamlopt`; there is no native backend for the JVM),
  `ocamldebug` (it speaks ocamlrun's debugger protocol), `ocamltest`, and the C runtime variants
  (`ocamlrund`, `ocamlruni`). `ocamlmklib` is installed but only links bytecode libraries
  (`-custom` and C stubs need a C toolchain; ocaml4j loads C stubs through `c-libs`).
- **Platform.** Configurations are captured per platform: `config/` is Linux x86_64's (also used
  on Linux AArch64) and `config-macos-aarch64/` macOS on Apple silicon's (`platform.sh` names the
  host; `capture-config.sh --no-wasm` captures one on a host without a wasm32 clang). They differ in
  `Config.architecture`, `system` and the C compiler and flags that build the stub libraries. The
  bytecode they produce is portable. Bytecode executables use a `#!` line naming `ocamlrun`, a
  script on Linux; macOS does not run a script as a `#!` interpreter, so there `bin/ocamlrun` is a
  small native program (compiled by `install-launchers.sh`) that runs the script
  (`libexec/ocamlrun.sh`). On macOS the bootstrap takes about 40 minutes on 10 cores.

## Self-hosting the JVM compiler

`backend/selfhost.sh` builds `ocamljc` from this toolchain without native OCaml: the bootstrapped
`ocamlc` compiles it to bytecode, which compiles `compiler-libs` and `ocamljc` to Java classes on
the interpreter; that compiler then rebuilds itself and the standard library on the JVM.
