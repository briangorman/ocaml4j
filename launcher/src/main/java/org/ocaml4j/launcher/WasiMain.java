package org.ocaml4j.launcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.EnvironmentAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.ByteSequence;

/**
 * Runs a WebAssembly WASI command (preview 1) on the JVM with GraalWasm: {@code ocamlj --wasi
 * module.wasm args...}. The toolchain's C programs run this way: ocamlyacc, compiled from the
 * OCaml distribution's yacc/ sources (toolchain/bootstrap/ocamlyacc/), so that the whole toolchain
 * runs on a JVM.
 *
 * <p>The module sees the host file system at "/", the process environment, stdin, stdout and
 * stderr; its exit status becomes the process's. WASI has no working directory of its own: the
 * module's start code is expected to change to $PWD (set here to the JVM's working directory).
 */
public final class WasiMain {
    private WasiMain() {}

    public static int run(Path module, String[] args) throws IOException {
        String[] argv = new String[args.length + 1];
        argv[0] = module.getFileName().toString().replaceFirst("\\.wasm$", "");
        System.arraycopy(args, 0, argv, 1, args.length);
        Context.Builder b = Context.newBuilder("wasm")
                .in(System.in).out(System.out).err(System.err)
                .arguments("wasm", argv)
                .option("wasm.Builtins", "wasi_snapshot_preview1")
                .option("wasm.WasiMapDirs", "/::/")
                .option("engine.WarnInterpreterOnly", "false")
                .allowIO(org.graalvm.polyglot.io.IOAccess.ALL)
                .allowEnvironmentAccess(EnvironmentAccess.INHERIT)
                .environment("PWD", Path.of("").toAbsolutePath().toString());
        try (Context c = b.build()) {
            Source s = Source.newBuilder("wasm", ByteSequence.create(Files.readAllBytes(module)), argv[0]).build();
            Value instance = c.eval(s).newInstance();
            instance.getMember("exports").getMember("_start").execute();
            return 0;
        } catch (PolyglotException e) {
            if (e.isExit()) return e.getExitStatus();
            System.err.println("ocamlj --wasi: " + e.getMessage());
            return 3;
        } finally {
            System.out.flush();
        }
    }
}
