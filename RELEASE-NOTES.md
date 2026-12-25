# Release notes

## 5.5.2-alpha-1 (unreleased)

The first public alpha of ocaml4j runs OCaml 5.5.2 on JDK 25 and supports calls in both directions
between OCaml and Java.

### What is included

- **`ocamljc`**, a compiler from OCaml to JVM class files. It uses OCaml's own type checker and
  middle end, supports separate compilation and `Dynlink`, and can compile itself.
- **A bytecode interpreter** on Truffle, for programs built with `ocamlc`, the toplevel and
  OCaml's own tools.
- **The `ocamlj` project tool.** It resolves opam and Maven dependencies into one lockfile, builds
  with Dune, and packages jars, standalone jars and libraries. A Maven plugin does the same from
  a Maven build.
- **Java from OCaml:** typed bindings generated for the Java classes a program mentions, and a PPX
  for method calls. **OCaml from Java:** a Java class generated from a module's signature.
- **C libraries** used by opam packages, through a bridge that implements OCaml's C API.
- **Editor support** with `ocamlj lsp`.
- OCaml 5 effects and domains, threads, `Unix` and `Str`.

### Compatibility

- 416 of the 444 tests that run from OCaml 5.5.2's own suite pass on the interpreter
  ([details](tests/testsuite/BASELINE.md), December 8).
- Of 32 opam package smoke programs, all match `ocamlrun` on the interpreter and 29 match when
  compiled. alcotest, cohttp and tls fail when compiled
  ([table](tests/compat/COMPATIBILITY.md), December 8).

### Performance

On the 14 Are We Fast Yet? benchmarks, compiled OCaml takes 1.57× Java's time on GraalVM and
1.48× on HotSpot, and 0.72× native `ocamlopt`'s on both
([results](backend/bench/results/2026-12-21/awfy/ocaml-java.md)).

### Requirements and platforms

- JDK 25. The SDK JAR runs the self-hosted compiler and OCaml bytecode tools on the JVM. Dune and the C bridge are available in the optional host archive. External opam packages and editor support require an opam switch.
- Linux x86-64 is the main development and test platform. Linux AArch64 and macOS on Apple silicon
  are also tested in CI. Windows is not supported.

### Known limitations

- Each release supports one OCaml version, because the bytecode format and the compiler's
  internals change between versions.
- `Unix.fork`, terminal control and general POSIX signal handling are missing. Handlers work for
  SIGINT, SIGTERM, SIGHUP, SIGUSR1, SIGUSR2 and SIGPIPE.
- `Gc.finalise` and `Gc.create_alarm` are accepted but never run. `Gc.finalise_last` works.
- `Gc.Memprof` is not supported.
- Fifteen functions of OCaml's public C API are not implemented
  ([list](capi/MISSING-API.md)).

### License

LGPL 2.1 with a linking exception, like OCaml's own. [LICENSE](LICENSE) · [NOTICE](NOTICE)
