package org.ocaml4j.ocaml4j;

import java.nio.file.Files;
import java.nio.file.Path;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/** opam-core's C primitives (opamCommonStubs.c, opamUnix.c) over Java APIs, for c-libs = "java". */
public final class OpamCoreStubs {
    private OpamCoreStubs() {}

    @Primitive("opam_is_executable")
    public static Object isExecutable(Object path) {
        Path p = Path.of(((MlString) path).toJavaString());
        return Values.bool(Files.isRegularFile(p) && Files.isExecutable(p));
    }

    @Primitive("opam_nproc")
    public static Object nproc(Object unit) {
        return (long) Runtime.getRuntime().availableProcessors();
    }

    /** The terminal width is not known to the JVM; opam's default. */
    @Primitive("opam_stdout_ws_col")
    public static Object stdoutWsCol(Object unit) {
        return 80L;
    }

    @Primitive("opam_uname")
    public static Object uname(Object unit) {
        String os = System.getProperty("os.name", "");
        String sysname = os.startsWith("Mac") ? "Darwin" : os;
        String arch = System.getProperty("os.arch", "");
        String machine = arch.equals("amd64") ? "x86_64" : arch;
        return Block.of(0, MlString.of(sysname), MlString.of(System.getProperty("os.version", "")), MlString.of(machine));
    }
}
