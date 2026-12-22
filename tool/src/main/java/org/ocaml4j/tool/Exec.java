package org.ocaml4j.tool;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

/** Runs external commands (opam, dune, java). */
final class Exec {
    private Exec() {}

    record Result(int status, String output) {}

    /** Runs a command, capturing combined output. */
    static Result capture(Path dir, List<String> cmd) {
        if (System.getenv("OCAMLJ_TRACE") != null) System.err.println("ocamlj: run " + String.join(" ", cmd)); // debugging
        try {
            Process p = new ProcessBuilder(cmd).directory(dir == null ? null : dir.toFile())
                    .redirectErrorStream(true).start();
            p.getOutputStream().close();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return new Result(p.waitFor(), out);
        } catch (IOException e) {
            throw new ToolException("cannot run " + cmd.get(0) + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException("interrupted");
        }
    }

    /** javac, its diagnostics on standard error; returns its exit status. */
    static int javacInherit(Path dir, List<String> cmd) {
        return inherit(dir, cmd);
    }

    /** Runs a command with inherited standard streams; returns its exit status. */
    static int inherit(Path dir, List<String> cmd) {
        return inherit(dir, cmd, java.util.Map.of());
    }

    /**
     * Set by `ocamlj lsp`, whose standard output carries the protocol: commands then write their
     * output to standard error.
     */
    static volatile boolean stdoutToStderr;

    /** Runs a command with inherited standard streams and extra environment variables. */
    static int inherit(Path dir, List<String> cmd, java.util.Map<String, String> env) {
        try {
            ProcessBuilder b = new ProcessBuilder(cmd).directory(dir == null ? null : dir.toFile()).inheritIO();
            if (stdoutToStderr) {
                b.redirectOutput(ProcessBuilder.Redirect.appendTo(new java.io.File("/dev/stderr")));
                b.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
            }
            b.environment().putAll(env);
            Process p = b.start();
            return p.waitFor();
        } catch (IOException e) {
            throw new ToolException("cannot run " + cmd.get(0) + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException("interrupted");
        }
    }

    /** Runs a command that must succeed; shows its output on failure. */
    static String check(Path dir, List<String> cmd, String what) {
        Result r = capture(dir, cmd);
        if (r.status() != 0) {
            throw new ToolException(what + " failed:\n" + r.output().strip());
        }
        return r.output();
    }
}
