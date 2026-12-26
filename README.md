# ocaml4j

ocaml4j runs OCaml 5.5.2 programs on JDK 25 and lets OCaml and Java call each other.
It includes a compiler that produces JVM classes, a bytecode interpreter that runs existing
OCaml programs and tools, and the `ocamlj` project tool for Dune, opam, and Maven dependencies.

[Quickstart](#quickstart) · [Libraries](#build-a-library-without-dune) · [Maven](#build-with-maven) · [Examples](#examples) · [Build from source](#build-from-source) · [Compatibility](#compatibility-and-performance)

## Quickstart

With JDK 25 and `ocaml4j-sdk-5.5.2-alpha-2.jar`, you can compile and run OCaml files
and build libraries without installing OCaml, opam, Dune or Maven. The JAR contains
the self-hosted JVM compiler, the compiled standard library and the bytecode interpreter.
It extracts its tools under `~/.cache/ocaml4j/sdk/` on first use.

```sh
sdk="$PWD/ocaml4j-sdk-5.5.2-alpha-2.jar"
printf 'let () = print_endline "Hello from OCaml"\n' > hello.ml
java -jar "$sdk" run hello.ml
```

To keep the compiled classes in `hello/classes/`, or run OCaml bytecode instead, use

```sh
java -jar "$sdk" compile hello.ml -o hello
java -jar "$sdk" run hello
java -jar "$sdk" ocamlc hello.ml -o hello.byte
java -jar "$sdk" ocamlrun hello.byte
```

The [source build](#build-from-source) produces the SDK locally. Its Maven coordinates are
`org.ocaml4j:ocaml4j-sdk:5.5.2-alpha-2`.

### Dune applications

The optional host archive includes Dune, the C bridge and the `ocamlj` and `ocamljc`
shell commands. Extract it and add its `bin` directory to `PATH`.

```sh
export PATH="/path/to/extracted-ocaml4j-sdk/bin:$PATH"
ocamlj new myapp && cd myapp
ocamlj run
ocamlj test
ocamlj uberjar
java -jar target/myapp-0.1.0-standalone.jar
```

## Build a library without Dune

The SDK JAR supports a flat directory of OCaml modules. Set `sdk` to the absolute path
of the JAR as in the quickstart. In an empty directory, create `src/arithmetic.ml` and `ocamlj.toml`:

```sh
mkdir src
echo 'let twice n = n * 2' > src/arithmetic.ml
cat > ocamlj.toml <<'EOF'
[project]
name = "example/arithmetic"

[library]
name = "arithmetic"

[java]
class = "example.Arithmetic"
module = "Arithmetic"
EOF
java -jar "$sdk" lib
```

The build writes `target/arithmetic-0.1.0.jar` and its POM. The archive equivalent is `ocamlj lib`. Java callers can use
`example.Arithmetic.twice(21)`. Omit the `[java]` section to package just the OCaml library.

With no `dune-project` or `dune` file at the project root and no `dune` file in the library
directory, `ocamlj` uses `ocamldep` to order the `.ml` and `.mli` files. Each file defines
a top-level module. Dune wrapping, preprocessing, native stubs and custom rules require a Dune project.

### Use one OCaml library from another

With an SDK built from this checkout, run `java -jar "$sdk" install` in the arithmetic
project above. This installs the JAR and POM in `~/.m2/repository`. The published
`5.5.2-alpha-2` SDK predates this command.

In a second library, add the dependency to `ocamlj.toml` and call `Arithmetic.twice 21`
from an OCaml module. Build the second library with `java -jar "$sdk" lib`.

```toml
[maven]
"example:arithmetic" = "0.1.0"
```

The SDK resolves transitive dependencies and orders their OCaml archives for linking.
Use the same OCaml version throughout and unique top-level module names across libraries.

## Build with Maven

The [Maven example](examples/maven-build/) reads the Java version from OCaml using a generated binding.

```ocaml
let () =
  let version = [%jvm Java.Lang.System.getProperty "java.version"] in
  Printf.printf "Hello from OCaml on Java %s\n" version
```

The alpha release targets OCaml 5.5.2 and uses `org.ocaml4j:ocaml4j-maven-plugin:5.5.2-alpha-2`.
After [building from source](#build-from-source), run these commands from the repository root
to install the plugin and its dependencies locally, verify the example and run the jar.

```sh
mvn -pl maven-plugin -am -DskipTests install
mvn -f examples/maven-build/pom.xml -Docamlj.home="$PWD" verify
java -jar examples/maven-build/target/maven-build-0.1.0-standalone.jar
```

`ocamlj.home` points to the built checkout. The [example POM](examples/maven-build/pom.xml)
binds `build` to compile, `test` to test and `uberjar` to package. The test creates a Java
`ArrayList` from OCaml and checks its size. The application prints the installed Java version.

## Documentation website

Run `python3 website/build.py` from the repository root and open `website/_site/index.html`.
The [site](website/) includes guides to project configuration, Java interop, packaging and
[example applications](examples/). The build checks links between pages and section anchors.

## How the project fits together

| Component | Role |
|---|---|
| [Compiler](backend/README.md) | `ocamljc` uses OCaml's type checker and compiler middle end through Clambda. It writes JVM class files directly, without `javac`. The project tool usually starts from typed `.cmt` files emitted by a Dune build. |
| [Core runtime](core/) | Both engines use the same Java implementations of OCaml values, primitives, exceptions, concurrency, and Java interop. Compiled programs can use the core without Truffle. |
| [Bytecode interpreter](runtime/) | A Truffle language loads OCaml bytecode and runs it using the core. This is the engine for bytecode programs and the bootstrap tools. GraalVM can JIT-compile hot interpreter paths. |
| [Launchers](launcher/) and [project tool](tool/) | `bin/ocamlj` dispatches between bytecode execution and project commands. Project commands resolve Maven and opam dependencies, generate typed Java bindings, run Dune, and package or run the result. |
| [Bindings and PPX](ocaml-lib/) | The `Jvm` library handles dynamic Java interop. Generated bindings and the method-call PPX expose typed Java calls to OCaml. Java facades expose selected OCaml functions back to Java. |
| [C API bridge](capi/) | Runs supported native C stubs. Depending on the library, the project tool can also use Java replacements. |
| [OCaml tool support](ocaml4j/) | Java stubs and Maven Resolver dependencies for the OCaml build tool. |
| [Maven plugin](maven-plugin/) | Builds an OCaml project as part of a Maven build. [Maven example](examples/maven-build/) |
| [Bootstrap](toolchain/bootstrap/README.md) and [tests](tests/) | The upstream OCaml tools can rebuild on the interpreter. Differential, compatibility, and benchmark suites exercise both execution paths. |

```mermaid
flowchart LR
  Source["OCaml source and dependencies"] --> Dune["Dune and ocamlc"]
  Source --> Compiler["ocamljc"]
  Dune -->|"typed .cmt files"| Compiler
  Dune -->|"OCaml bytecode"| Interpreter["Truffle interpreter"]
  Compiler -->|"JVM classes"| Core["Shared Java runtime"]
  Interpreter --> Core
```

## Commands and their OCaml equivalents

| Familiar tool or task | ocaml4j command |
|---|---|
| `ocamlopt`, ahead-of-time compilation | `ocamljc hello.ml -o hello` writes JVM classes and a run script. |
| `ocamlc`, bytecode compilation | `ocamlj ocamlc hello.ml -o hello.byte` invokes OCaml's bytecode compiler with JVM interop support. The bootstrap also installs an `ocamlc` that runs on the JVM. |
| `ocamlrun`, run bytecode | `ocamlj hello.byte` runs bytecode on the Truffle interpreter. |
| `ocaml`, interactive toplevel | `ocamlj repl` runs the OCaml toplevel on the JVM. |
| Dune and opam project workflow | `ocamlj build`, `run`, and `test` coordinate Dune, opam, and Maven for a project described by `ocamlj.toml`. |
| Tools such as `ocamldep`, `ocamllex`, and `ocamlyacc` | `ocamlj toolchain bootstrap` installs them under `toolchain/target/ocaml-5.5.2/bin` by default. |
| JVM distribution | `ocamlj jar` or `ocamlj uberjar` packages an application. `ocamlj lib` and `deploy` build and publish a library through Maven. |

## Bootstrap and self-hosting

You can build the project with a native OCaml switch, or bootstrap the toolchain without native
OCaml. The two bootstrap stages serve different purposes.

1. **Build the JVM runtime and launcher with Maven.** These Java components run the seed compiler.
2. **Bootstrap the upstream OCaml toolchain.** `ocamlj toolchain bootstrap` verifies the OCaml 5.5.2
   source archive and runs the distribution's `boot/ocamlc` bytecode on the Truffle interpreter.
   Upstream Makefile targets then build the standard library, tools, and toplevel. The bootstrap
   runs `ocamlyacc` through a bundled WebAssembly build. `ocamlj toolchain check` exercises the
   installed tools. [Source bootstrap details](toolchain/bootstrap/README.md)
3. **Self-host the JVM compiler.** `backend/selfhost.sh` builds `ocamljc.byte` with the newly
   installed `ocamlc`. That bytecode program runs on the interpreter and compiles the standard
   library, compiler-libs, and `ocamljc` to JVM classes. The JVM compiler rebuilds itself against
   the rebuilt library. `--fixpoint` compiles one more stage and compares the generated Java and
   OCaml compilation artifacts. [Self-host script](backend/selfhost.sh)

From a Linux or macOS (Apple silicon) source checkout with JDK 25, Maven, make, Bash, `patch`, and a C compiler on `PATH`:

```sh
scripts/capped.sh -m 6G -t 1200 mvn -DskipTests package
bin/ocamlj toolchain bootstrap
bin/ocamlj toolchain check
backend/selfhost.sh --fixpoint
backend/_build/selfhost/jvm3/ocamljc -help
```

The source bootstrap ships configurations for Linux x86-64 and macOS on Apple silicon. See its documentation for platform
limits, prerequisites, and the independent upstream OCaml compiler fixpoint check.

## Build from source

Use JDK 25 (GraalVM CE for faster Truffle interpretation), Maven 3.9, Python 3,
GNU make, Bash, `patch`, and an active opam switch with OCaml 5.5.2. From a Linux
checkout, run the following commands to build the native compiler launcher and its JVM standard library.

```sh
opam install dune ocamlfind
scripts/capped.sh -m 6G -t 1200 mvn -DskipTests package
bin/ocamlj toolchain bootstrap
(cd backend && ../scripts/capped.sh -m 4G -t 600 opam exec -- dune build)
backend/jstd.sh
export PATH="$PWD/bin:$PATH"
```

On macOS (Apple silicon), the same steps work. `bin/ocamlj toolchain bootstrap` is optional there as
on Linux: without it, `backend/jstd.sh` configures a copy of the opam switch's OCaml sources. The
GraalVM archive keeps the JDK under `Contents/Home`, which `env.sh` and the launchers handle. The
scripts run on the system's Bash 3.2. `scripts/capped.sh` cannot cap memory without systemd, so it
limits the JVM heap and wall-clock time instead. The examples' service tests use podman, or docker
where podman is not installed (`OCAMLJ_CONTAINER` chooses).

To build the SDK, keep the OCaml 5.5.2 switch on `PATH`. The release build uses the
native compiler for the first stage. The resulting JVM compiler then compiles itself.

```sh
backend/selfhost.sh --release
sdk=$(scripts/package-sdk.py)
tests/sdk-smoke.sh "$sdk"
```

The script writes an executable JAR to `target/release/`. With the same inputs,
`mvn -f sdk/pom.xml package` builds the standalone Maven module. If you skipped
the bootstrap, supply the OCaml source directory containing `LICENSE` with
`--ocaml-source DIR` or `-Docaml.sources=/absolute/path` respectively.

Use `--archive` for shell launchers or `--with-dune` for a host archive with Dune and
the native bridge. `--toolchain DIR` accepts the output of `scripts/build-jvm-toolchain.sh DIR`.
For Maven applications using C stubs, add the matching `ocaml4j-core` classifier
(`capi-linux-x86_64`, `capi-linux-aarch64` or `capi-macos-aarch64`) alongside the core JAR.

`mvn verify` runs the standard test suite. `-Pcompile-immediately` runs every interpreted
OCaml function through Truffle's compiler on first call, and `-Pinterpreter-only` disables
that compilation. `-Ptestsuite` runs OCaml's upstream suite on the interpreter, while
`-Ptestsuite-jvm` tests the JVM compiler. Architecture smoke tests live in [tests/qemu](tests/qemu/README.md).

## Resource safety

`bin/ocamlj` runs programs with a 4 GB maximum heap and a 4 GB main-thread stack, and raises
`Stack_overflow` after 2M nested OCaml calls (well before the JVM stack is exhausted). The test launcher uses a memory-capped systemd scope where available and a timeout
elsewhere. [Resource caps](scripts/capped.sh)

## Projects (`ocamlj` tool)

```sh
ocamlj new myapp && cd myapp     # ocamlj.toml, dune-project, src/, test/
# add Maven and opam dependencies to ocamlj.toml:
#   [maven]  "com.h2database:h2" = "2.3.232"
#   [opam]   yojson = "*"    # requires a selected opam switch
ocamlj run                           # resolve deps (writes ocamlj.lock), dune build, run
ocamlj test                          # run the project tests
ocamlj uberjar                       # target/myapp-0.1.0-standalone.jar, runs with java -jar
ocamlj licenses                      # licenses of everything that would be bundled
```

**Backends.** `run`, `test`, `jar` and `uberjar` compile the program to Java classes with ocamljc,
OCaml's compiler with a Java back end. Dune still builds the bytecode, so
ppx, the generated bindings and editors work as before; ocamljc then compiles each unit the
program links from its typed tree (the `.cmt` file next to its `.cmi`), once per content, into
`~/.cache/ocamlj/compiled`. A compiled program runs on the runtime's core without the
interpreter, and its jars hold no bytecode. opam packages not built by dune install no `.cmt`
files: the first compiled build reinstalls them in the project's switch with `-bin-annot`. To run
the bytecode on the Truffle interpreter instead, set `[build] backend = "interpreter"` (or
`OCAMLJ_BACKEND=interpreter`).

Java classes are modules named after their package. `ocamlj` generates typed bindings for the
classes the sources mention. Add `jbind` to dune's `libraries` to use them. New projects include
the js_of_ocaml-style method-call PPX. Older projects can copy the `preprocess` and
`preprocessor_deps` fields from the [binding tour](examples/bindgen-tour/test/dune).

```ocaml
let conn : Java.Sql.Connection.t =
  [%jvm Java.Sql.DriverManager.getConnection "jdbc:h2:mem:demo"] in
let st : Java.Sql.Statement.t = conn#!createStatement () in
ignore (st#!execute "CREATE TABLE t (id INT)");
let rs : Java.Sql.ResultSet.t = st#!executeQuery "SELECT COUNT(*) FROM t" in
while rs#!next () do Printf.printf "%d\n" (rs#!getInt 1) done
```

`obj#!meth args` calls a method and `obj#!.field` reads a field; `[%jvm M.f args]` calls a static
method or (`create`) a constructor. The ppx picks the generated function from the receiver's class
(known from an annotation, a constructor or an earlier call) and the arguments' types, and leaves
the type checking to the compiler; when it cannot tell, it says what to annotate. `obj#!Map.size ()`
names the class explicitly.

Generated module functions are also callable directly, for example
`Java.Sql.ResultSet.getInt_int rs 1`. Overloads get a suffix from their parameter types.
`long` is `int64`, and a `String` result that may
be null is an `option` when annotated `@Nullable` or listed under `[bindgen] nullable`; so are the
arguments a listed callback receives (`Callback.onCompletion`'s exception, null on success). Avoid
`open Java.Util` (it shadows `List`); use module aliases. A class named like a package shares its
module with it (`Java.Awt.Image.t` and `Java.Awt.Image.BufferedImage`); a lower-case class name is
capitalised (`Org.Apache.Spark.Sql.Functions` for `functions`).

Every class module also has helpers that keep code typed where Java takes or returns `Object`,
arrays or collections:

| helper | does |
|---|---|
| `Node.upcast n` | any subtype as the class (`:>` works too, but needs `n`'s exact type) |
| `StructField.array_of_list l` | a Java array of the class from an OCaml list |
| `Java.Util.List.to_list l` (any `Iterable`'s module) | the elements, typed by the collection's type argument |
| `Java.Lang.String.of_string`/`to_string`, `Long.of_int`/`to_int`, `Integer`, `Double`, `Boolean` | OCaml values boxed as Java objects and back, for `Object` and generic parameters |
| `Jvm.null_typed` | `null` for an object parameter that accepts it |
| `Jvm.Array.ints n` (`longs`, `doubles`, `booleans`) | a new primitive array |

Java classes of the project itself (a class some Java API needs, such as a serializable function)
go in `java/`; `ocamlj` compiles them against the Maven jars, generates bindings for them like
the Maven jars' classes, and puts them on the class path of `run`, `test` and the jars (`stubs/` is for Java implementations of C primitives). Options for the
JVM that `run` and `test` start go in `[run] jvm-options = ["-Xmx3g", "--add-opens=..."]`; for a
jar, pass them to `java`.

An OCaml library can be used from Java: with `[library]` and `[java] class = "org.example.Shapes"`,
`module = "Shapes"` in `ocamlj.toml`, `ocamlj lib`/`deploy` package it with a Java class generated
from the module's signature. Every value is exported (only those marked `[@@jvm.export]` when any
are), with records as Java records, variants as sealed interfaces, `option` as `Optional`, lists
as `List`, functions as `java.util.function` interfaces and abstract types as opaque handles; see
[`examples/shapes-java`](examples/shapes-java/src/test/java/example/ShapesTest.java). With the
compiled backend the jar carries the program as classes, loaded in a class loader of its own (so
several OCaml libraries can share a JVM), and depends only on `ocaml4j-core`. The facade binds
registered closures once on first use. Compiled calls enter the closure's code directly when
the arity matches. Curried applications use the runtime's general application path.

Exceptions declared in the exported signature generate nested subclasses of
`org.ocaml4j.api.OCamlError`. For example, catch `Shapes.InvalidRadiusException` for
`exception Invalid_radius of string * float` and read its `arg0` and `arg1` fields.
Inline records keep their field names. OCaml pattern matching identifies the constructor.
Undeclared exceptions and unsupported payloads still arrive as `OCamlError`.

A local named module type containing ordinary monomorphic values and functions becomes
a Java record in signature order. Give modules and unary functors explicit signatures
such as `module Increment : Transform` and `module Twice (X : Transform) : Transform`.
Java can pass either an exported module or a record with Java callbacks.

```java
Shapes.Transform plusTwo = Shapes.twice(Shapes.increment());
Shapes.Transform plusSix = Shapes.twice(new Shapes.Transform(3, x -> x + 3));
long result = plusSix.apply().apply(4L);  // 10
```

Nested modules, abstract type members and higher-order functors are outside this mapping.

**Editors.** Select an opam switch for editor support. `ocamlj lsp` is a language server for any LSP editor: ocaml-lsp (installed into the
project's switch on first use) plus Java. Completing `Java.Util.Concurrent.` offers the class
path's packages and classes with their Javadoc; once a class is mentioned, its bindings are
generated from the unsaved text and its members complete and type-check; `obj#!` completes the
methods of `obj`'s class, taken from its type. Configure the editor to start `ocamlj lsp` in the
project directory, for example Emacs eglot:
`(add-to-list 'eglot-server-programs '((tuareg-mode caml-mode) . ("ocamlj" "lsp")))`, or Neovim:
`vim.lsp.start({ name = "ocamlj", cmd = { "ocamlj", "lsp" }, root_dir = vim.fs.root(0, "ocamlj.toml") })`.
`tests/lsp/run.py` plays a scripted editor session against it.

**Optional opam packages.** To use external packages in `[opam]`, select a switch with
`OCAMLJ_OPAM_SWITCH` or `opam-switch` under `[build]`. The project tool creates the selected
switch if needed and installs Dune and the requested packages. This leaves your current switch
unchanged. Without a switch, the SDK uses its bundled tools and a source checkout uses OCaml
and Dune from `PATH`. Maven dependencies work in either mode.

`ocamlj run` and `test` search the selected toolchain for C stubs. The jar commands bundle
these libraries with checksums from `ocamlj.lock`. Native libraries they link against remain
system dependencies. See [examples](examples/).

## Single programs

```sh
# Plain OCaml program
ocamlc hello.ml -o hello.byte
bin/ocamlj hello.byte

# Program that calls Java: compile with ocamlj ocamlc (ocamlc + the Jvm library)
bin/ocamlj ocamlc users.ml -o users.byte
bin/ocamlj --cp h2-2.3.232.jar users.byte
./users.byte             # also works: the #! line points at bin/ocamlj

# Compiled to Java classes instead of interpreted (ocamljc)
bin/ocamljc util.mli util.ml main.ml -o out    # files in link order; stdlib, unix, str, threads, dynlink
out/run args...
bin/ocamljc -shared -I out plugin.ml -o plugin.cmxs   # a plugin: Dynlink.loadfile "plugin.cmxs"
```

`bin/ocamljc` compiles programs that use the standard library. For opam packages or Java bindings, use a
project (compiled is the default backend), or build with `ocamlfind ocamlc -bin-annot` and run
`ocamlj compiled prog.byte`.

Example (`tests/jdbc/users.ml` and friends have more):

```ocaml
let s = Jvm.of_string and i = Jvm.of_int

let () =
  Jvm.with_resource
    (Jvm.call_static "java.sql.DriverManager" "getConnection" [| s "jdbc:h2:mem:demo" |])
    (fun conn ->
      Jvm.with_resource (Jvm.call conn "createStatement" [||]) (fun st ->
        ignore (Jvm.call st "execute" [| s "CREATE TABLE t (id INT)" |]);
        ignore (Jvm.call st "execute" [| s "INSERT INTO t VALUES (42)" |]);
        Jvm.with_resource (Jvm.call st "executeQuery" [| s "SELECT id FROM t" |]) (fun rs ->
          while Jvm.to_bool (Jvm.call rs "next" [||]) do
            Printf.printf "%d\n" (Jvm.to_int (Jvm.call rs "getInt" [| i 1 |]))
          done)))
```

## Examples

- Generate typed bindings for [H2/JDBC](examples/jdbc-json/) or [Jackson](examples/jackson/).
- Run [Kafka](examples/kafka/), [Kafka with Spark](examples/kafka-spark/),
  [Netty HTTP](examples/netty-http/), or a [JavaFX desktop app](examples/javafx-calculator/).
- Export OCaml types and functions to [a plain Java project](examples/shapes-java/).
- [Build and package an OCaml app with Maven](examples/maven-build/).

## Compatibility and performance

Both engines support OCaml 5 effects, domains, systhreads, and the `Unix` and `Str` libraries.
The interpreter can run effects with the JDK continuation backend or with frame replay.
To select frame replay for a bytecode program, run `ocamlj --fibers=unwind program.byte`.

Known gaps include `fork`, general POSIX signal handling and terminal control in
`Unix`. OCaml handlers can be installed for SIGINT, SIGTERM, SIGHUP, SIGUSR1, SIGUSR2 and
SIGPIPE; while a SIGTERM or SIGHUP handler is installed, it replaces the JVM's shutdown.
Systhreads share a per-domain master lock as in OCaml 5 (`-Docamlj.masterLock=false` lets them
run in parallel). `Gc.finalise_last` runs, but `Gc.finalise` and `Gc.create_alarm` are accepted and never run
(passing the dead value back would need Java finalization); `Gc.full_major` returns once dead
weak pointers are cleared and their finalisers have run; ephemeron data that refers to its own
ephemeron keeps it alive. GC statistics approximate JVM collections and start counting OCaml allocations when queried.
Native C stubs require the system libraries they link against, such as libgmp or libz; `c-libs = "java"`
replaces them with Java stubs so that jars need no native code.

Linux x86-64 is the primary development and test platform. The project also has a Linux AArch64
smoke suite that runs under QEMU. The CI matrix includes macOS on AArch64 (both engines, `re` and zarith through the C API bridge, checked on macOS 15).
[Architecture tests](tests/qemu/README.md) · [CI workflow](.github/workflows/ci.yml)

For compatibility counts and known failures, see the [upstream test baseline](tests/testsuite/BASELINE.md)
and [opam package compatibility results](tests/compat/COMPATIBILITY.md). The peer suite compares
ocaml4j with native OCaml, Java, Scala, and Clojure on GraalVM and HotSpot C2. It reports
steady-state timings and separate JSON CLI startup and memory measurements.
Workloads of the Renaissance suite, written in all four JVM languages, are also measured by
Renaissance's own harness, and the 14 Are We Fast Yet? benchmarks, ported to OCaml, Scala 3
and Clojure, on GraalVM and HotSpot. In the December 21 AWFY runs, compiled OCaml took 1.57× Java's
time on GraalVM and 1.48× on HotSpot, and 0.72× native ocamlopt's on both
([results](backend/bench/results/2026-12-21/awfy/ocaml-java.md)).
[Benchmark reports](backend/bench/PEERS.md) · [Renaissance comparison](backend/bench/renaissance/README.md) ·
[AWFY comparison](backend/bench/awfy/README.md) ·
[Reproduce the benchmarks](backend/README.md#peer-benchmark-runs)

### Steady-state benchmarks

Across 17 cases, compiled ocaml4j took **0.82×** the time of native OCaml,
**1.31×** the time of Java and **1.27×** the time of Scala 3.
Each comparison is the geometric mean of the per-case time ratios using the displayed
timings. A ratio below 1 means ocaml4j finished faster.

Times are in milliseconds. **Bold** marks the fastest displayed time in each row.

| Workload | ocaml4j | Native OCaml | Java | Scala 3 |
|---|---:|---:|---:|---:|
| fib | **1.7** | 2.6 | 2.7 | 2.5 |
| binarytrees | **34.4** | 53.9 | 51.6 | 39.7 |
| nbody | 8.3 | **7.7** | 8.3 | 8.3 |
| spectralnorm | 5.6 | 15.6 | **5.4** | **5.4** |
| fannkuch | 169.8 | 201.5 | **161.6** | 172.7 |
| mapfunctor | 80.1 | 78.5 | **26.2** | 129.9 |
| hashtbl | 36.7 | 50.8 | **27.9** | 44.3 |
| polylist | 18.2 | **13.0** | 16.9 | 19.7 |
| knucleotide | 217.7 | 215.4 | **147.1** | 167.0 |
| boyer | 82.0 | 142.6 | **79.4** | 82.7 |
| parallelwordcount/1 | 10.1 | 13.0 | 4.3 | **2.4** |
| parallelwordcount/2 | 5.5 | 7.5 | 2.2 | **1.4** |
| parallelwordcount/4 | 3.6 | 4.2 | 1.4 | **1.2** |
| higherorder/known | **0.8** | 1.0 | **0.8** | **0.8** |
| higherorder/dynamic | 0.9 | 1.1 | **0.8** | **0.8** |
| higherorder/escaping | 3.3 | **2.8** | **2.8** | 3.2 |
| jsoncli | 3.4 | 3.0 | 2.2 | **1.3** |

Measured December 26, 2026 on Linux x86-64 with an AMD Ryzen 9 9955HX, OCaml 5.5.2
(`ocamlopt` and `ocamljc`), GraalVM CE 25.0.2 and Scala 3.10.1. Each case ran in
one process per language for 12 iterations. The table shows the median of the final six.
All outputs matched native OCaml. These workloads measure whole programs and do not
isolate the cost of Java calls into OCaml.

[Full results including Clojure](backend/bench/results/2026-12-26/peers.md) · [Benchmark runner](backend/bench/peers.py)

```sh
python3 backend/bench/peers.py --iters 12 --forks 1 --md peers.md
```

## License

LGPL 2.1 with the ocaml4j linking exception. [LICENSE](LICENSE) · [NOTICE](NOTICE)
