package org.ocaml4j.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** `ocamlj new NAME`: a project skeleton. */
final class Scaffold {
    private Scaffold() {}

    /** Links against the runtime's primitives (flags written by `ocamlj deps`, see Generated). */
    static final String LINK_FLAGS = "(link_flags (:include %{project_root}/" + Generated.DIR + "/link_flags.sexp))";

    static void create(Path dir, String name) throws IOException {
        if (Files.exists(dir) && Files.list(dir).findAny().isPresent()) {
            throw new ToolException(dir + " already exists and is not empty");
        }
        String artifact = name.contains("/") ? name.substring(name.indexOf('/') + 1) : name;
        String module = artifact.replace('-', '_');
        Files.createDirectories(dir.resolve("src"));
        Files.createDirectories(dir.resolve("test"));
        write(dir, "ocamlj.toml", """
                [project]
                name    = "%s"
                version = "0.1.0"
                main    = "src/main"          # dune executable (src/main.bc)

                [maven]
                # "com.h2database:h2" = "2.3.232"

                [opam]
                # yojson = "2.2.2"

                [bindgen]
                # Typed bindings are generated for every Java class the sources mention
                # (Java.Util.ArrayList, Org.H2.Driver, ...). Also bind:
                # classes  = ["java.util.concurrent.Executors"]
                # packages = ["java.sql"]
                # nullable = ["java.sql.ResultSet.getString"]   # String/object results that may be null -> option

                [build]
                # opam-switch = "ocamlj-5.5.2"   # switch holding [opam] packages (created on first use)
                # backend = "interpreter"         # run the bytecode on the interpreter instead of compiling to Java classes
                """.formatted(name.contains("/") ? name : "com.example/" + name));
        write(dir, "dune-project", "(lang dune 3.0)\n");
        write(dir, "src/dune", """
                (executable
                 (name main)
                 (modes byte)
                 (libraries jvm jbind)
                 %s
                 %s)
                """.formatted(Generated.PPX, LINK_FLAGS));
        write(dir, "src/main.ml", """
                (* Entry point of %s. Java classes are modules named after their package:
                   ocamlj generates typed bindings for every class mentioned in the sources.
                   obj#!meth args calls a method; [%%jvm M.f args] a static method or constructor. *)
                let () =
                  let version = [%%jvm Java.Lang.System.getProperty "java.version"] in
                  let sb = [%%jvm Java.Lang.StringBuilder.create "Hello from OCaml on Java "] in
                  ignore (sb#!append version);
                  print_endline (sb#!toString ())
                """.formatted(module));
        write(dir, "test/dune", """
                (executables
                 (names test_main)
                 (modes byte)
                 (libraries jvm jbind)
                 %s
                 %s)
                """.formatted(Generated.PPX, LINK_FLAGS));
        write(dir, "test/test_main.ml", """
                (* Every test/*.bc executable is run by `ocamlj test`; a non-zero exit is a failure. *)
                let () =
                  let l = [%jvm Java.Util.ArrayList.create ()] in
                  ignore (l#!add [%jvm Java.Lang.Integer.valueOf 1]);
                  assert (l#!size () = 1);
                  print_endline "test_main: ok"
                """);
        write(dir, ".gitignore", "_build/\ntarget/\n" + Generated.DIR + "/\n");
    }

    private static void write(Path dir, String file, String content) throws IOException {
        Files.writeString(dir.resolve(file), content);
    }
}
