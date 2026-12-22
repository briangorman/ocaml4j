package org.ocaml4j.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

/**
 * C API conformance: a project's own C stubs (tests/capi-stubs) exercise OCaml's C API through the
 * bridge and print the same output as on ocamlrun (tests/capi-stubs/run.sh, which caps every process).
 */
class CApiStubsTest {
    @Test
    void stubsMatchOcamlrun() throws Exception {
        Path root = Path.of("..").toAbsolutePath().normalize();
        Process p = new ProcessBuilder("bash", root.resolve("tests/capi-stubs/run.sh").toString())
                .redirectErrorStream(true).start();
        p.getOutputStream().close();
        String out = new String(p.getInputStream().readAllBytes());
        assertEquals(0, p.waitFor(), out);
    }
}
