package org.ocaml4j.tool;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** The ocaml4j installation: runtime jars and OCaml-side libraries. Set by bin/ocamlj (-Docamlj.home). */
final class Home {
    private Home() {}

    static Path root() {
        String h = System.getProperty("ocamlj.home");
        if (h == null) throw new ToolException("ocamlj.home is not set (run through bin/ocamlj)");
        return Path.of(h);
    }

    /** Jars that make up the runtime: the launcher and its dependencies (Truffle, polyglot, core, runtime). */
    static List<Path> runtimeJars() {
        Path launcher = root().resolve("launcher/target");
        List<Path> jars = new ArrayList<>();
        Path jar = launcher.resolve("ocaml4j-launcher-" + Ocamlj.RUNTIME_VERSION + ".jar");
        if (!Files.isRegularFile(jar)) {
            throw new ToolException("Missing launcher: " + jar + " (run mvn package in " + root() + ")");
        }
        jars.add(jar);
        try (Stream<Path> s = Files.list(launcher.resolve("lib"))) {
            // GraalWasm runs only the toolchain's ocamlyacc (ocamlj --wasi), never an app
            s.filter(p -> p.toString().endsWith(".jar") && !p.getFileName().toString().startsWith("wasm-language-"))
                    .sorted().forEach(jars::add);
        } catch (java.io.IOException e) {
            throw new ToolException("runtime not built: " + launcher.resolve("lib"));
        }
        return jars;
    }

    static Path jvmLibrarySources() {
        return root().resolve("ocaml-lib/jvm");
    }

    static String javac() {
        String jh = System.getProperty("java.home");
        return jh == null ? "javac" : Path.of(jh, "bin", "javac").toString();
    }

    static String java() {
        String jh = System.getProperty("java.home");
        return jh == null ? "java" : Path.of(jh, "bin", "java").toString();
    }
}
