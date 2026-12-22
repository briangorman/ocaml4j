# A project built by the OCaml toolchain running on the JVM

`src/` uses a ppx (`[@@deriving sexp_of]`), a menhir grammar and an ocamllex lexer. Everything that
builds it (dune, ocamlc, ocamldep, menhir, ocamllex, the ppx driver) runs on ocaml4j.

```sh
scripts/build-jvm-toolchain.sh            # once, where opam is available
export OCAMLJ=$PWD/bin/ocamlj PATH=$PWD/toolchain/target/ocaml-5.5.2-jvm/bin:$PATH
cd examples/jvm-toolchain && dune build ./src/main.bc && ./_build/default/src/main.bc
```

The machine that builds needs only a JDK (GraalVM recommended): verified in an
`eclipse-temurin:25-jre` container with the GraalVM JDK and this repository mounted.
