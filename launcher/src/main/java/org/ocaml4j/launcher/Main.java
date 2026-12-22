package org.ocaml4j.launcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.ByteSequence;
import org.ocaml4j.core.Primitives;

/**
 * The ocamlj launcher: {@code ocamlj [-p] program.byte [args...]}.
 * Jars given with {@code --cp} are put on the JVM classpath by the bin/ocamlj script.
 */
public final class Main {
    private static final String LANGUAGE = "ocaml";
    private static final String MIME_TYPE = "application/x-ocaml-bytecode";
    /**
     * Stack size of the thread running OCaml code; OCaml programs recurse deeply. Only the pages
     * actually used consume memory. With BYTES_PER_CALL this gives a limit of 2M nested OCaml calls.
     */
    private static final long STACK_SIZE = Long.getLong("ocamlj.stackSize", 4L << 30);
    /**
     * Java stack bytes budgeted per OCaml call when deriving ocaml.MaxCallDepth: about twice the
     * worst case measured (~600-1000 bytes interpreted, ~300 compiled), leaving headroom so that
     * Stack_overflow is raised long before the JVM stack is exhausted.
     */
    private static final long BYTES_PER_CALL = Long.getLong("ocamlj.bytesPerCall", 2048);

    private Main() {}

    static long stackSize() {
        return STACK_SIZE;
    }

    static long maxCallDepth() {
        return Math.min(Integer.MAX_VALUE, STACK_SIZE / BYTES_PER_CALL);
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.err.println("usage: ocamlj [--cp jars] program.byte [args...]");
            System.err.println("       ocamlj -p     (list the primitives this runtime provides)");
            System.exit(2);
        }
        if (args[0].equals("-p")) {
            for (String p : Primitives.advertisedNames()) {
                System.out.println(p);
            }
            return;
        }
        if (args[0].equals("--wasi") && args.length >= 2) {
            System.exit(WasiMain.run(Path.of(args[1]), Arrays.copyOfRange(args, 2, args.length)));
            return;
        }
        Path program = Path.of(args[0]);
        String[] programArgs = Arrays.copyOfRange(args, 1, args.length);
        int[] status = {0};
        Throwable[] failure = {null};
        Thread main = new Thread(null, () -> {
            try {
                status[0] = run(program, programArgs);
            } catch (Throwable t) {
                failure[0] = t;
            }
        }, "ocaml-main", STACK_SIZE);
        main.start();
        main.join();
        if (failure[0] != null) {
            System.err.println("ocamlj: " + failure[0]);
            if (Boolean.getBoolean("ocamlj.debug")) failure[0].printStackTrace();
            System.exit(3);
        }
        System.out.flush();
        System.exit(status[0]);
    }

    static int run(Path program, String[] programArgs) throws IOException {
        return run(Files.readAllBytes(program), program.toString(), programArgs);
    }

    /** Runs a program on a thread with a large stack; returns its exit status. */
    public static int runOnLargeStack(byte[] bytes, String name, String[] programArgs) throws InterruptedException {
        int[] status = {0};
        Throwable[] failure = {null};
        Thread main = new Thread(null, () -> {
            try {
                status[0] = run(bytes, name, programArgs);
            } catch (Throwable t) {
                failure[0] = t;
            }
        }, "ocaml-main", STACK_SIZE);
        main.start();
        main.join();
        if (failure[0] != null) {
            System.err.println("ocamlj: " + failure[0]);
            if (Boolean.getBoolean("ocamlj.debug")) failure[0].printStackTrace();
            return 3;
        }
        return status[0];
    }

    /**
     * Compilation policy, unless set with -Dpolyglot.engine.NAME. Measured on the benchmark suite
     * and the compiler (tests/bench/suite/README.md): with Truffle's default multi-tier policy,
     * first-tier compilations (no inlining, frame accesses kept) ran slower than the uncompiled
     * loop, and a function with a hot loop called only a few times never reached the second tier
     * (spectralnorm 5x slower after a few iterations). One tier: steady state 0.96x -> 0.80x
     * ocamlrun on the suite's geometric mean, compiling typecore.ml 12.5 -> 8.3 s. Two compiler
     * threads instead of Truffle's default (about a quarter of the cores) cost nothing measurable
     * and leave the cores to the program and to parallel builds.
     */
    static java.util.Map<String, String> engineDefaults() {
        java.util.Map<String, String> options = new java.util.HashMap<>();
        if (System.getProperty("polyglot.engine.MultiTier") == null) options.put("engine.MultiTier", "false");
        if (System.getProperty("polyglot.engine.CompilerThreads") == null) options.put("engine.CompilerThreads", "2");
        return options;
    }

    static int run(byte[] bytes, String name, String[] programArgs) {
        Path program = Path.of(name);
        // Both launcher entry points exit the JVM after evaluation, including when the
        // program leaves detached domains running. Closing this context would fail while
        // those daemon threads are still executing.
        org.ocaml4j.core.Io.processStdio = true;
        try {
            Context context = Context.newBuilder(LANGUAGE)
                .in(System.in)
                .out(System.out)
                .err(System.err)
                .arguments(LANGUAGE, programArgs)
                .option("ocaml.MaxCallDepth", Long.toString(Math.min(Integer.MAX_VALUE, STACK_SIZE / BYTES_PER_CALL)))
                .option("engine.WarnVirtualThreadSupport", "false")
                .options(engineDefaults())
                .allowAllAccess(true)
                .build();
            Source source = Source.newBuilder(LANGUAGE, ByteSequence.create(bytes), program.toString())
                    .mimeType(MIME_TYPE)
                    .buildLiteral();
            Value result = context.eval(source);
            return result.asInt();
        } catch (PolyglotException e) {
            if (e.isExit()) return e.getExitStatus();
            if (e.isHostException()) {
                Throwable host = e.asHostException();
                System.err.println("ocamlj: internal error: " + host);
                if (Boolean.getBoolean("ocamlj.debug")) host.printStackTrace();
                return 3;
            }
            System.err.println("ocamlj: " + e.getMessage());
            if (Boolean.getBoolean("ocamlj.debug")) e.printStackTrace();
            return 3;
        }
    }
}
