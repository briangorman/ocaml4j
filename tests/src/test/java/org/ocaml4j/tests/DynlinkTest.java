package org.ocaml4j.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

/** Bytecode Dynlink, compared with ocamlrun (tests/dynlink/run.sh, which caps every process). */
class DynlinkTest {
    @Test
    void loadsCmoAndCma() throws Exception {
        Path root = Path.of("..").toAbsolutePath().normalize();
        Process p = new ProcessBuilder("bash", root.resolve("tests/dynlink/run.sh").toString())
                .redirectErrorStream(true).start();
        p.getOutputStream().close();
        String out = new String(p.getInputStream().readAllBytes());
        assertEquals(0, p.waitFor(), out);
    }
}
