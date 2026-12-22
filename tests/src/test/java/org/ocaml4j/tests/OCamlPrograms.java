package org.ocaml4j.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.Assumptions;

/** Helpers to compile OCaml programs with ocamlc and run them under ocamlrun or ocamlj. */
final class OCamlPrograms {
    private OCamlPrograms() {}

    static final Path ROOT = Path.of(System.getProperty("ocaml4j.root", "..")).toAbsolutePath().normalize();

    record Result(int status, String stdout, String stderr) {}

    /**
     * Per-process timeout. Emulated runs (tests/qemu/run.sh) raise this because QEMU
     * translates the generated machine code; the deep-recursion group is the slow one.
     */
    static final int TIMEOUT_SECONDS =
            Integer.parseInt(System.getenv().getOrDefault("OCAMLJ_TEST_TIMEOUT", "300"));

    /** The command prefix running an OCaml 5.5 tool, or null if none is installed. */
    static List<String> ocamlTool(String tool) {
        if (is55(version(List.of(tool)))) return List.of(tool);
        List<String> viaOpam = List.of("opam", "exec", "--switch=5.5.2", "--", tool);
        if (is55(version(viaOpam))) return viaOpam;
        return null;
    }

    private static boolean is55(String versionOutput) {
        return versionOutput.matches("(?s).*\\b5\\.5\\.\\d+.*");
    }

    private static String version(List<String> cmd) {
        try {
            List<String> c = new ArrayList<>(cmd);
            c.add("-version");
            Process p = new ProcessBuilder(c).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            return p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0 ? out : "";
        } catch (IOException | InterruptedException e) {
            return "";
        }
    }

    static List<String> requireTool(String tool) {
        List<String> t = ocamlTool(tool);
        Assumptions.assumeTrue(t != null, "OCaml 5.5 " + tool + " is not installed");
        return t;
    }

    static Result exec(List<String> cmd, Path dir) throws IOException, InterruptedException {
        return exec(cmd, dir, Map.of());
    }

    private static Result exec(List<String> cmd, Path dir, Map<String, String> env)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile());
        pb.environment().putAll(env);
        // No shared class-data archive in tests: parallel JVMs would race to write it (bin/ocamlj CDS).
        pb.environment().putIfAbsent("OCAMLJ_CDS", "0");
        pb.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
        Path out = Files.createTempFile(dir, "out", ".txt");
        Path err = Files.createTempFile(dir, "err", ".txt");
        pb.redirectOutput(out.toFile());
        pb.redirectError(err.toFile());
        Process p = pb.start();
        if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new AssertionError("timed out after " + TIMEOUT_SECONDS + "s: " + cmd);
        }
        return new Result(p.exitValue(), Files.readString(out), Files.readString(err));
    }

    /** Copies sources into a fresh directory and compiles them to prog.byte with the given compiler command. */
    static Path compile(List<String> compiler, List<Path> sources, Path workRoot, String name, String... extra)
            throws IOException, InterruptedException {
        Path dir = Files.createDirectories(workRoot.resolve(name.replace('/', '_')));
        List<String> cmd = new ArrayList<>(compiler);
        cmd.addAll(List.of(extra));
        for (Path src : sources) {
            Path copy = dir.resolve(src.getFileName());
            Files.copy(src, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            cmd.add(copy.getFileName().toString());
        }
        cmd.add("-o");
        cmd.add("prog.byte");
        Result r = exec(cmd, dir);
        assertEquals(0, r.status(), "compilation failed:\n" + r.stdout() + r.stderr());
        return dir.resolve("prog.byte");
    }

    /**
     * Prefix that runs a command in its own memory-capped systemd scope (scripts/capped.sh), so a
     * runaway test is killed alone instead of taking down the terminal running the build.
     */
    static List<String> capped(String memory, int seconds) {
        return List.of(ROOT.resolve("scripts/capped.sh").toString(), "-m", memory, "-t", Integer.toString(seconds));
    }

    static Result runOcamlj(Path program, String classpath) throws IOException, InterruptedException {
        return runOcamlj(program, classpath, Map.of());
    }

    static Result runOcamlj(Path program, String classpath, Map<String, String> env)
            throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(capped("6G", TIMEOUT_SECONDS));
        cmd.add(ROOT.resolve("bin/ocamlj").toString());
        if (classpath != null) {
            cmd.add("--cp");
            cmd.add(classpath);
        }
        cmd.add(program.toString());
        return exec(cmd, program.getParent(), env);
    }

    static List<Path> sources(String dir, String glob) throws IOException {
        try (Stream<Path> s = Files.walk(ROOT.resolve(dir))) {
            return s.filter(p -> p.getFileSystem().getPathMatcher("glob:" + glob).matches(p.getFileName()))
                    .sorted().toList();
        }
    }

    /** All jars on the test classpath whose file names start with the prefix, as a classpath string. */
    static String jarsOnClasspath(String prefix) {
        StringBuilder sb = new StringBuilder();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            if (Path.of(entry).getFileName().toString().startsWith(prefix)) {
                if (sb.length() > 0) sb.append(File.pathSeparator);
                sb.append(entry);
            }
        }
        if (sb.length() == 0) throw new AssertionError(prefix + " jars not on the test classpath");
        return sb.toString();
    }

    /** A jar on the test classpath whose file name starts with the given prefix. */
    static String jarOnClasspath(String prefix) {
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            if (Path.of(entry).getFileName().toString().startsWith(prefix)) return entry;
        }
        throw new AssertionError(prefix + " jar not on the test classpath");
    }
}
