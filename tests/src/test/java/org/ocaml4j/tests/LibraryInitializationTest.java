package org.ocaml4j.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LibraryInitializationTest {
    @TempDir
    Path work;

    @Test
    void rejectsAnInterpretedLibraryThatRaisesDuringInitialization() throws Exception {
        var compiler = OCamlPrograms.requireTool("ocamlc");
        Path source = work.resolve("broken.ml");
        Files.writeString(source, """
                let () = Callback.register "ready" (fun () -> 42)
                let () = failwith "initialization failed"
                """);
        Path bytecode = OCamlPrograms.compile(compiler, List.of(source), work, "broken");

        Path probe = work.resolve("Probe.java");
        Files.writeString(probe, """
                import org.ocaml4j.launcher.OCamlLibrary;
                class Probe {
                    public static void main(String[] args) {
                        try {
                            OCamlLibrary.instance(args[0]);
                        } catch (IllegalStateException e) {
                            if (e.getCause() != null && e.getCause().getMessage().contains("initialization failed")) return;
                            throw e;
                        }
                        throw new AssertionError("library load returned after failed initialization");
                    }
                }
                """);
        Path launcher = OCamlPrograms.ROOT.resolve("launcher/target");
        String classpath = launcher.resolve("ocaml4j-launcher-" + System.getProperty("ocaml4j.version") + ".jar")
                + File.pathSeparator + launcher.resolve("lib/*");
        var command = new ArrayList<>(OCamlPrograms.capped("4G", OCamlPrograms.TIMEOUT_SECONDS));
        command.addAll(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "--enable-native-access=ALL-UNNAMED",
                "--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED",
                "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
                "-cp", classpath, probe.toString(), bytecode.toString()));
        var result = OCamlPrograms.exec(command, work);
        assertEquals(0, result.status(), result.stdout() + result.stderr());
    }
}
