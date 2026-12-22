package org.ocaml4j.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/**
 * OCaml programs that call Java (they cannot run on ocamlrun). Each program has
 * a checked-in .expected file with its combined output.
 *
 * <ul>
 *   <li>tests/jvm: JDK classes through the Jvm module (checkpoint C);</li>
 *   <li>tests/jdbc: JDBC against H2 (checkpoint D);</li>
 *   <li>tests/netty: an echo server with OCaml subclasses of Netty handlers (M3).</li>
 * </ul>
 */
class InteropTest {
    @TempDir
    Path work;

    private static List<String> ocamljc() {
        OCamlPrograms.requireTool("ocamlc");
        return List.of(OCamlPrograms.ROOT.resolve("bin/ocamlj").toString(), "ocamlc");
    }

    @TestFactory
    Stream<DynamicTest> jdkPrograms() throws Exception {
        List<String> compiler = ocamljc();
        return OCamlPrograms.sources("tests/jvm", "*.ml").stream().map(src ->
                DynamicTest.dynamicTest(src.getFileName().toString(), () ->
                        check(compiler, List.of(src), src, null)));
    }

    @TestFactory
    Stream<DynamicTest> jdbcPrograms() throws Exception {
        List<String> compiler = ocamljc();
        Path util = OCamlPrograms.ROOT.resolve("tests/jdbc/jdbc_util.ml");
        String h2 = OCamlPrograms.jarOnClasspath("h2-");
        return OCamlPrograms.sources("tests/jdbc", "*.ml").stream()
                .filter(p -> !p.equals(util))
                .map(src -> DynamicTest.dynamicTest(src.getFileName().toString(), () ->
                        check(compiler, List.of(util, src), src, h2)));
    }

    @TestFactory
    Stream<DynamicTest> nettyPrograms() throws Exception {
        List<String> compiler = ocamljc();
        String netty = OCamlPrograms.jarsOnClasspath("netty-");
        return OCamlPrograms.sources("tests/netty", "*.ml").stream().map(src ->
                DynamicTest.dynamicTest(src.getFileName().toString(), () ->
                        check(compiler, List.of(src), src, netty)));
    }

    private void check(List<String> compiler, List<Path> sources, Path main, String classpath) throws Exception {
        String name = main.getFileName().toString().replace(".ml", "");
        Path prog = OCamlPrograms.compile(compiler, sources, work, name);
        Map<String, String> env = Map.of();
        if (name.equals("virtual_fiber")) {
            classpath += File.pathSeparator + OCamlPrograms.ROOT.resolve("tests/target/test-classes");
            String options = System.getenv().getOrDefault("OCAMLJ_JAVA_OPTS", "");
            env = Map.of("OCAMLJ_JAVA_OPTS", options
                    + " -Djdk.virtualThreadScheduler.parallelism=1 -Djdk.virtualThreadScheduler.maxPoolSize=1");
        }
        OCamlPrograms.Result r = OCamlPrograms.runOcamlj(prog, classpath, env);
        Path expectedFile = main.resolveSibling(name + ".expected");
        String expected = Files.readString(expectedFile);
        assertEquals(expected, r.stdout() + r.stderr(), "output of " + name);
        assertEquals(0, r.status(), "exit status of " + name);
    }

    static List<String> list(String... xs) {
        return new ArrayList<>(List.of(xs));
    }
}
