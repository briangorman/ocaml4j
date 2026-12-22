package org.ocaml4j.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/**
 * Test layer 1: every tests/ocaml/**.ml program must behave
 * identically under ocamlrun and ocamlj (stdout, stderr, exit status).
 */
class DifferentialTest {
    @TempDir
    Path work;

    @TestFactory
    Stream<DynamicTest> programsMatchOcamlrun() throws Exception {
        List<String> ocamlc = OCamlPrograms.requireTool("ocamlc");
        List<String> ocamlrun = OCamlPrograms.requireTool("ocamlrun");
        // OCAMLJ_DIFF_PROGRAMS: a regex on the program names, to run a subset (tests/qemu/run.sh)
        java.util.regex.Pattern only = java.util.regex.Pattern.compile(
                System.getenv().getOrDefault("OCAMLJ_DIFF_PROGRAMS", ".*"));
        return OCamlPrograms.sources("tests/ocaml", "*.ml").stream()
                .filter(src -> only.matcher(OCamlPrograms.ROOT.resolve("tests/ocaml").relativize(src).toString()).matches())
                .map(src -> {
            String name = OCamlPrograms.ROOT.resolve("tests/ocaml").relativize(src).toString();
            return DynamicTest.dynamicTest(name, () -> {
                Path prog = OCamlPrograms.compile(ocamlc, List.of(src), work, name, flags(src));
                var cmd = new java.util.ArrayList<>(ocamlrun);
                cmd.add(prog.toString());
                OCamlPrograms.Result expected = OCamlPrograms.exec(cmd, prog.getParent());
                OCamlPrograms.Result actual = OCamlPrograms.runOcamlj(prog, null);
                assertEquals(expected.stdout(), actual.stdout(), "stdout");
                assertEquals(expected.stderr(), actual.stderr(), "stderr");
                assertEquals(expected.status(), actual.status(), "exit status");
            });
        });
    }

    @Test
    void osrSeesGlobalsInitializedAfterTheLoop() throws Exception {
        List<String> compiler = OCamlPrograms.requireTool("ocamlc");
        Path a = Files.writeString(work.resolve("a.ml"), """
                let x =
                  let total = ref 0 in
                  for i = 1 to 2_000_000 do total := !total + i done;
                  !total
                """);
        Path b = Files.writeString(work.resolve("b.ml"), """
                let () = Printf.printf "%d\\n" A.x
                """);
        Path program = OCamlPrograms.compile(compiler, List.of(a, b), work, "osr-initialization", "-g");
        String options = System.getenv().getOrDefault("OCAMLJ_JAVA_OPTS", "");
        var result = OCamlPrograms.runOcamlj(program, null, Map.of("OCAMLJ_JAVA_OPTS",
                options + " -Dpolyglot.engine.BackgroundCompilation=false"));
        assertEquals(0, result.status(), result.stderr());
        assertEquals("2000001000000\n", result.stdout());
    }

    /** Extra ocamlc flags from a first line of the form (* ocamlc-flags: -g *). */
    static String[] flags(Path src) throws java.io.IOException {
        String first;
        try (var r = Files.newBufferedReader(src)) {
            first = r.readLine();
        }
        var m = java.util.regex.Pattern.compile("\\(\\* ocamlc-flags: (.*?) \\*\\)").matcher(first == null ? "" : first);
        return m.find() ? m.group(1).trim().split("\\s+") : new String[0];
    }
}
