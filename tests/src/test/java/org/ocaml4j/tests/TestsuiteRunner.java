package org.ocaml4j.tests;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Runs OCaml's own test suite (ocaml/testsuite at the matching version) on
 * ocamlj (test layer 2).
 *
 * <p>Each test file starts with an ocamltest header {@code (* TEST ... *)}.
 * This runner supports the common forms: an empty header, or one made only of
 * {@code flags}, {@code ocamlc_flags}, {@code modules}, {@code readonly_files},
 * {@code arguments}, {@code exit_status} and {@code bytecode}/{@code native}
 * blocks. Everything else (expect tests, toplevel, native-only, custom build
 * steps, libraries such as unix) is skipped with a reason.
 *
 * <p>The oracle is ocamlrun: a test passes when ocamlj produces the same
 * combined stdout/stderr and exit status as ocamlrun for the same bytecode.
 *
 * <p>Usage: {@code TestsuiteRunner [filter] [--report file]}. Results are
 * written as one line per test: {@code STATUS test-path [reason]}.
 */
public final class TestsuiteRunner {
    public static final String OCAML_VERSION = "5.5.2";
    /** sha256 of the release tarball (caml.inria.fr/pub/distrib), which includes the testsuite. */
    static final String TARBALL_SHA256 = "0b2fa96469edb7dd770afba8bcab72808ebb308fe5d3b9379f42d7956523fa86";

    /**
     * PASS/FAIL: run and compared with ocamlrun. SKIP: applies to a bytecode runtime but the runner
     * cannot build it yet. NA: does not apply to ocamlj and is left out of the totals (tests of the
     * compiler, typechecker, toplevel or tools; compile-only tests; native code; other configurations
     * such as Windows, flambda or 32-bit).
     */
    public enum Status { PASS, FAIL, SKIP, NA }

    public record Result(String test, Status status, String reason) {
        String line() {
            return status + " " + test + (reason == null || reason.isEmpty() ? "" : " " + reason);
        }
    }

    /** The ocamltest header; "TEST_BELOW" only marks that the header is at the end of the file. */
    private static final Pattern HEADER_START = Pattern.compile("\\(\\* TEST\\s");
    private static final Pattern ASSIGN = Pattern.compile("([a-z_]+)\\s*\\+?=\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Set<String> SUPPORTED_VARS = Set.of(
            "flags", "ocamlc_flags", "modules", "readonly_files", "arguments", "exit_status", "reference",
            "ocamlrunparam");
    /** Variables that only affect native compilation or messages; ignored. */
    private static final Set<String> IGNORED_VARS = Set.of(
            "ocamlopt_flags", "ocamlopt_byte_exit_status", "ocamlopt_opt_exit_status", "compiler_reference",
            "compiler_output");
    /** Header items that are compatible with "compile with ocamlc and run the program". */
    private static final Set<String> RUN_ITEMS = Set.of(
            "bytecode", "native", "run", "check-program-output",
            "setup-ocamlc.byte-build-env", "ocamlc.byte", "check-ocamlc.byte-output",
            "setup-ocamlopt.byte-build-env", "ocamlopt.byte", "check-ocamlopt.byte-output",
            "setup-ocamlopt.opt-build-env", "ocamlopt.opt", "check-ocamlopt.opt-output",
            "no-tsan", "not-windows", "not-msvc", "arch64", "flat-float-array", "libunix", "hasunix",
            "hassysthreads", "hasstr", "not-target-windows", "multicore", "not_macos_amd64_tsan");
    /** Header items requiring a configuration other than ocamlj's (64-bit Unix bytecode, flat float arrays, no flambda). */
    private static final Set<String> OTHER_CONFIGURATION = Set.of(
            "flambda", "libwin32unix", "windows", "windows-unicode", "target-windows", "msvc", "mingw", "cygwin",
            "no-flat-float-array", "arch32", "arch_power", "arch_arm", "arch_arm64", "arch_amd64", "arch_i386",
            "arch_riscv", "arch_s390x", "function_sections", "tsan", "frame_pointers", "naked_pointers");
    /** Individual tests of OCaml's own heap implementation, which ocamlj does not have. */
    private static final Map<String, String> NOT_APPLICABLE_TESTS = Map.of(
            "lazy/minor_major_force.ml", "tests the minor heap (caml_obj_is_shared)");
    /** Test variables that drive tools other than the runtime (debugger, ocamldoc, compiler output). */
    private static final Set<String> TOOL_VARS = Set.of(
            "ocamldebug_script", "ocamldoc_backend", "ocamldoc_flags", "csharp_cmd", "ocamllex_flags",
            "compiler_directory_suffix", "ocamlyacc_flags");
    /** Header items marking tests of the toplevel, expect tests and tools rather than the runtime. */
    private static final Set<String> NOT_RUNTIME = Set.of(
            "expect", "toplevel", "ocamldoc", "ocamldebug", "ocaml", "toplevel.opt", "ocamlnat",
            "native-compiler", "ocamlyacc", "ocamllex");
    /** Libraries from the test suite itself that the runner can build. */
    private static final Set<String> TEST_LIBRARIES = Set.of("testing");
    /** Libraries of the OCaml distribution: the ocamlc flags that link them. */
    private static final Map<String, List<String>> SYSTEM_LIBRARIES = Map.of(
            "unix", List.of("-I", "+unix", "unix.cma"),
            "systhreads", List.of("-I", "+unix", "-I", "+threads", "unix.cma", "threads.cma"),
            "str", List.of("-I", "+str", "str.cma"));

    private final Path suite;
    private final Path work;
    private final List<String> ocamlc;
    private final List<String> ocamlrun;
    private final Path ocamlj;
    /** For compiled code (ocamljc): the compiled stdlib and core's class path. */
    private Path jstd;
    private String coreClasspath;

    public TestsuiteRunner(Path suite, Path work, List<String> ocamlc, List<String> ocamlrun, Path ocamlj) {
        this.suite = suite;
        this.work = work;
        this.ocamlc = ocamlc;
        this.ocamlrun = ocamlrun;
        this.ocamlj = ocamlj;
    }

    /**
     * Runs each test compiled by ocamljc (backend/jc.sh against the stdlib in jstd) instead of
     * its bytecode on ocamlj; the reference stays ocamlrun.
     */
    public TestsuiteRunner compiled(Path jstd, String coreClasspath) {
        this.jstd = jstd;
        this.coreClasspath = coreClasspath;
        return this;
    }

    // ------------------------------------------------------------------ obtaining the suite

    /** Downloads and unpacks testsuite/ of the OCaml release into the cache, once. */
    public static Path fetchSuite(Path cache) throws IOException, InterruptedException {
        Path root = cache.resolve("ocaml-" + OCAML_VERSION);
        Path tests = root.resolve("testsuite/tests");
        if (Files.isDirectory(tests)) return tests;
        Files.createDirectories(cache);
        Path tarball = cache.resolve("ocaml-" + OCAML_VERSION + ".tar.gz");
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
        // The release tarball: since OCaml 5.4, git archives (GitHub's tag tarballs) leave out
        // testsuite/tests (testsuite/Makefile says so)
        String series = OCAML_VERSION.substring(0, OCAML_VERSION.lastIndexOf('.'));
        HttpRequest req = HttpRequest.newBuilder(URI.create("https://caml.inria.fr/pub/distrib/ocaml-" + series
                + "/ocaml-" + OCAML_VERSION + ".tar.gz")).build();
        HttpResponse<Path> resp = client.send(req, HttpResponse.BodyHandlers.ofFile(tarball));
        if (resp.statusCode() != 200) throw new IOException("download failed: HTTP " + resp.statusCode());
        String sha;
        try {
            sha = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(tarball)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        if (!sha.equals(TARBALL_SHA256)) {
            Files.delete(tarball);
            throw new IOException("ocaml-" + OCAML_VERSION + ".tar.gz: sha256 " + sha + ", expected " + TARBALL_SHA256);
        }
        Process p = new ProcessBuilder("tar", "xzf", tarball.toString(), "-C", cache.toString(),
                "ocaml-" + OCAML_VERSION + "/testsuite").inheritIO().start();
        if (p.waitFor() != 0) throw new IOException("tar failed");
        Files.delete(tarball);
        return tests;
    }

    // ------------------------------------------------------------------ header parsing

    record Spec(Map<String, String> vars, List<String> libraries, String skipReason, boolean applicable) {}

    static Spec skip(String reason) {
        return new Spec(Map.of(), List.of(), reason, true);
    }

    /** A test that does not apply to ocamlj (see Status.NA). */
    static Spec notApplicable(String reason) {
        return new Spec(Map.of(), List.of(), reason, false);
    }

    static Spec parseHeader(String source) {
        Matcher m = HEADER_START.matcher(source);
        if (!m.find()) return skip("no TEST header");
        // the header ends at the "*)" that closes it: comments inside it nest (lib-unix/kill)
        int depth = 1, end = m.end();
        for (; end < source.length() - 1 && depth > 0; end++) {
            if (source.startsWith("(*", end)) { depth++; end++; }
            else if (source.startsWith("*)", end)) { depth--; end++; }
        }
        if (depth > 0) return skip("no TEST header");
        String header = source.substring(m.end(), end - 2);
        header = header.replaceAll("(?s)\\(\\*.*?\\*\\)", " "); // comments inside the header
        // tests of tools or other configurations are not applicable, whatever their variables
        for (String tok : ASSIGN.matcher(header).replaceAll(" ").split("[\\s;{}]+")) {
            if (NOT_RUNTIME.contains(tok)) return notApplicable("compiler, toplevel or tool test (" + tok + ")");
            if (OTHER_CONFIGURATION.contains(tok)) return notApplicable("other configuration (" + tok + ")");
        }
        Map<String, String> vars = new LinkedHashMap<>();
        Matcher a = ASSIGN.matcher(header);
        StringBuilder rest = new StringBuilder();
        int last = 0;
        while (a.find()) {
            rest.append(header, last, a.start());
            last = a.end();
            String name = a.group(1);
            String value = a.group(2).replace("\\\"", "\"");
            if (name.equals("ocaml_script_as_argument")) return notApplicable("toplevel test (script)");
            if (name.equals("ocamlc_byte_exit_status") && !value.equals("0")) {
                return notApplicable("tests a compilation error");
            }
            if (name.equals("compile_only")) return notApplicable("compile-only test");
            if (TOOL_VARS.contains(name)) return notApplicable("tool test (" + name + ")");
            if (name.equals("ocamlc_byte_exit_status") || IGNORED_VARS.contains(name)) continue;
            if (!SUPPORTED_VARS.contains(name)) return skip("custom build (variable " + name + ")");
            vars.put(name, value);
        }
        rest.append(header.substring(last));
        List<String> libraries = new ArrayList<>();
        List<String> items = new ArrayList<>();
        for (String tok : rest.toString().split("[\\s;{}]+")) {
            if (!tok.isEmpty()) items.add(tok);
        }
        boolean explicitPipeline = false;
        boolean runs = false;
        boolean bytecode = false;
        boolean native_ = false;
        for (int i = 0; i < items.size(); i++) {
            String tok = items.get(i);
            if (tok.equals("include") && i + 1 < items.size()) {
                String lib = items.get(++i);
                if (TEST_LIBRARIES.contains(lib) || SYSTEM_LIBRARIES.containsKey(lib)) libraries.add(lib);
                else return skip("needs library " + lib);
                continue;
            }
            if (NOT_RUNTIME.contains(tok)) return notApplicable("compiler, toplevel or tool test (" + tok + ")");
            if (OTHER_CONFIGURATION.contains(tok)) return notApplicable("other configuration (" + tok + ")");
            if (tok.equals("skip")) return skip("skipped by the test itself");
            if (!RUN_ITEMS.contains(tok)) return skip("needs configuration or action " + tok);
            if (tok.equals("bytecode")) bytecode = true;
            if (tok.equals("native")) native_ = true;
            if (tok.equals("ocamlc.byte")) {
                explicitPipeline = true;
                bytecode = true;
            }
            if (tok.equals("ocamlopt.byte") || tok.equals("ocamlopt.opt")) native_ = true;
            if (tok.equals("run")) runs = true;
        }
        if (native_ && !bytecode) return notApplicable("native code only");
        if (explicitPipeline && !runs) return notApplicable("compile-only test");
        return new Spec(vars, libraries, null, true);
    }

    // ------------------------------------------------------------------ running

    public List<Result> run(String filter, int parallelism) throws Exception {
        List<Path> files;
        try (Stream<Path> s = Files.walk(suite)) {
            files = s.filter(p -> p.toString().endsWith(".ml"))
                    .filter(p -> filter == null || suite.relativize(p).toString().contains(filter))
                    .sorted().toList();
        }
        ExecutorService pool = Executors.newFixedThreadPool(parallelism);
        List<Future<Result>> futures = new ArrayList<>();
        for (Path f : files) {
            String source = Files.readString(f, StandardCharsets.ISO_8859_1);
            if (!source.contains("(* TEST")) continue; // helper module of another test
            futures.add(pool.submit(() -> runOne(f, source)));
        }
        List<Result> results = new ArrayList<>();
        for (Future<Result> fu : futures) results.add(fu.get());
        pool.shutdown();
        results.sort((x, y) -> x.test().compareTo(y.test()));
        return results;
    }

    private Result runOne(Path file, String source) {
        String name = suite.relativize(file).toString();
        try {
            Spec spec = NOT_APPLICABLE_TESTS.containsKey(name)
                    ? notApplicable(NOT_APPLICABLE_TESTS.get(name)) : parseHeader(source);
            if (spec.skipReason() != null) {
                return new Result(name, spec.applicable() ? Status.SKIP : Status.NA, spec.skipReason());
            }
            Path dir = Files.createDirectories(work.resolve(name.replace('/', '_').replace(".ml", "")));
            Path srcDir = file.getParent();
            List<String> cmd = new ArrayList<>(ocamlc);
            cmd.addAll(words(spec.vars().getOrDefault("flags", "")));
            cmd.addAll(words(spec.vars().getOrDefault("ocamlc_flags", "")));
            List<String> jcArgs = new ArrayList<>(compiledFlags(cmd.subList(ocamlc.size(), cmd.size())));
            for (String f : words(spec.vars().getOrDefault("readonly_files", ""))) {
                copy(srcDir.resolve(f), dir.resolve(f));
            }
            for (String lib : spec.libraries()) {
                if (SYSTEM_LIBRARIES.containsKey(lib)) {
                    cmd.addAll(SYSTEM_LIBRARIES.get(lib));
                    continue;
                }
                Path libDir = suite.getParent().resolve("lib");
                for (String ext : new String[] {".mli", ".ml"}) {
                    Path f = libDir.resolve(lib + ext);
                    if (Files.exists(f)) {
                        copy(f, dir.resolve(f.getFileName()));
                        cmd.add(f.getFileName().toString());
                        jcArgs.add(f.getFileName().toString());
                    }
                }
            }
            for (String m : words(spec.vars().getOrDefault("modules", ""))) {
                copy(srcDir.resolve(m), dir.resolve(m));
                if (m.endsWith(".ml") || m.endsWith(".mli")) {
                    cmd.add(m);
                    jcArgs.add(m);
                } else return new Result(name, Status.SKIP, "module kind not supported: " + m);
            }
            copy(file, dir.resolve(file.getFileName()));
            Path mli = srcDir.resolve(file.getFileName().toString().replace(".ml", ".mli"));
            if (Files.exists(mli)) {
                copy(mli, dir.resolve(mli.getFileName()));
                cmd.add(mli.getFileName().toString());
                jcArgs.add(mli.getFileName().toString());
            }
            cmd.add(file.getFileName().toString());
            jcArgs.add(file.getFileName().toString());
            cmd.add("-o");
            cmd.add("prog.byte");
            Run compile = exec(cmd, dir, 300);
            if (compile.status != 0) {
                return new Result(name, Status.SKIP, "does not compile with ocamlc (expected for this test)");
            }
            if (jstd != null) {
                // the program compiled by ocamljc, into jvm/ (before the run directories are copied)
                List<String> jc = new ArrayList<>(List.of(
                        OCamlPrograms.ROOT.resolve("backend/jc.sh").toString(), jstd.toString(),
                        dir.resolve("jvm").toString()));
                jc.addAll(jcArgs);
                Run built = exec(jc, dir, 900);
                if (built.status != 0) {
                    return new Result(name, Status.FAIL, "ocamljc failed:" + firstError(built.output));
                }
            }
            Path referenceDir = copyRunDirectory(dir, "native-runtime");
            Path actualDir = copyRunDirectory(dir, "jvm-runtime");
            String params = spec.vars().getOrDefault("ocamlrunparam", "");
            List<String> args = words(spec.vars().getOrDefault("arguments", ""));
            List<String> ref = new ArrayList<>(OCamlPrograms.capped("4G", 300));
            ref.addAll(ocamlrun);
            ref.add("prog.byte");
            ref.addAll(args);
            Run expected = exec(ref, referenceDir, 300, params);
            if (expected.timedOut) return new Result(name, Status.SKIP, "ocamlrun timed out");
            // Each run gets its own memory-capped scope; several run in parallel.
            List<String> act = new ArrayList<>(OCamlPrograms.capped(jstd != null ? "5G" : "4G", 300));
            if (jstd != null) {
                act.addAll(List.of("java", "-Xmx2g", "--enable-native-access=ALL-UNNAMED",
                        "--sun-misc-unsafe-memory-access=allow", "--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED",
                        "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
                        "-Docamljc.argv0=prog.byte", // as the reference: some tests read their executable
                        "-cp", coreClasspath + ":" + jstd.resolve("classes") + ":" + dir.resolve("jvm/classes"), "Main"));
            } else {
                act.add(ocamlj.toString());
                act.add("prog.byte");
            }
            act.addAll(args);
            Run actual = exec(act, actualDir, 300, params);
            if (actual.timedOut) return new Result(name, Status.FAIL, "timeout");
            if (actual.status != expected.status) {
                return new Result(name, Status.FAIL, "exit status " + actual.status + ", expected "
                        + expected.status + firstLine(actual.output));
            }
            String expectedOutput = expected.output.replace(referenceDir.toString(), dir.toString());
            String actualOutput = actual.output.replace(actualDir.toString(), dir.toString());
            if (!actualOutput.equals(expectedOutput)
                    && !matchesReference(file, spec, actual.status, actualOutput)) {
                return new Result(name, Status.FAIL, "output differs" + firstDifference(expectedOutput, actualOutput));
            }
            return new Result(name, Status.PASS, null);
        } catch (Exception e) {
            return new Result(name, Status.FAIL, "runner error: " + e);
        }
    }

    /**
     * Whether the output is the one the test's own reference file (upstream's expectation) gives,
     * for tests whose ocamlrun output varies from run to run (thread scheduling): only when the
     * test has no other checks and exits with 0.
     */
    private static boolean matchesReference(Path file, Spec spec, int status, String output) throws IOException {
        if (status != 0 || spec.vars().containsKey("reference")) return false;
        Path ref = file.resolveSibling(file.getFileName().toString().replaceFirst("\\.ml$", ".reference"));
        return Files.exists(ref) && Files.readString(ref).equals(output);
    }

    private static Path copyRunDirectory(Path dir, String name) throws IOException {
        // Both runtimes need the original fixtures. A test can create, remove or modify them.
        List<Path> files;
        try (Stream<Path> paths = Files.walk(dir)) {
            files = paths.filter(Files::isRegularFile)
                    .filter(file -> !file.startsWith(dir.resolve("native-runtime")))
                    .toList();
        }
        Path run = Files.createDirectory(dir.resolve(name));
        for (Path file : files) copy(file, run.resolve(dir.relativize(file)));
        return run;
    }

    /** ocamlc flags that ocamljc takes: without the libraries' (compiled into the stdlib). */
    private static List<String> compiledFlags(List<String> flags) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < flags.size(); i++) {
            String f = flags.get(i);
            if (f.equals("-I") && i + 1 < flags.size() && flags.get(i + 1).startsWith("+")) {
                i++;
                continue;
            }
            if (f.endsWith(".cma") || f.endsWith(".cmo") || f.equals("-custom")) continue;
            out.add(f);
        }
        return out;
    }

    private static String firstError(String output) {
        for (String l : output.split("\n")) {
            if (l.contains("rror") || l.contains("xception")) return " " + clip(l.trim());
        }
        return firstLine(output);
    }

    private static String firstLine(String s) {
        for (String l : s.split("\n")) {
            if (l.contains("ocamlj:") || l.contains("Fatal error") || l.contains("Exception")) {
                return ": " + l.trim().substring(0, Math.min(160, l.trim().length()));
            }
        }
        return "";
    }

    private static String firstDifference(String exp, String act) {
        String[] e = exp.split("\n", -1);
        String[] a = act.split("\n", -1);
        for (int i = 0; i < Math.max(e.length, a.length); i++) {
            String x = i < e.length ? e[i] : "<eof>";
            String y = i < a.length ? a[i] : "<eof>";
            if (!x.equals(y)) {
                String hint = firstLine(act);
                return " at line " + (i + 1) + ": expected [" + clip(x) + "] got [" + clip(y) + "]" + hint;
            }
        }
        return "";
    }

    private static String clip(String s) {
        return s.length() > 80 ? s.substring(0, 80) + "..." : s;
    }

    private static void copy(Path from, Path to) throws IOException {
        Files.createDirectories(to.getParent());
        Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING);
    }

    static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        for (String w : s.trim().split("\\s+")) {
            // sources are read as Latin-1 (any bytes); names and arguments in a TEST block are
            // UTF-8 (unicode/見.ml: modules="néant.ml")
            if (!w.isEmpty()) out.add(new String(w.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
        }
        return out;
    }

    private record Run(int status, String output, boolean timedOut) {}

    private static Run exec(List<String> cmd, Path dir, int timeoutSeconds) throws IOException, InterruptedException {
        return exec(cmd, dir, timeoutSeconds, "");
    }

    private static Run exec(List<String> cmd, Path dir, int timeoutSeconds, String params)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true);
        if (!params.isEmpty()) pb.environment().put("OCAMLRUNPARAM", params);
        pb.environment().put("OCAMLJ_CDS", "0"); // no shared class-data archive in parallel tests
        pb.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
        Path out = Files.createTempFile(dir, "out", ".txt");
        pb.redirectOutput(out.toFile());
        Process p = pb.start();
        boolean done = p.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!done) {
            p.descendants().forEach(ProcessHandle::destroyForcibly);
            p.destroyForcibly();
            p.waitFor();
        }
        String output = new String(Files.readAllBytes(out), StandardCharsets.ISO_8859_1);
        Files.deleteIfExists(out);
        return new Run(done ? p.exitValue() : -1, output, !done);
    }

    // ------------------------------------------------------------------ reporting

    /** Parallel test processes: at most 8, and at most one per 6 GB of RAM (each is capped at 4 GB). */
    public static int parallelism() {
        long ram = ((com.sun.management.OperatingSystemMXBean)
                java.lang.management.ManagementFactory.getOperatingSystemMXBean()).getTotalMemorySize();
        int byMemory = (int) Math.max(1, ram / (6L << 30));
        int byCpu = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
        return Math.min(8, Math.min(byMemory, byCpu));
    }

    public static String summary(List<Result> results) {
        Map<String, int[]> byDir = new TreeMap<>();
        int[] total = new int[4];
        for (Result r : results) {
            String dir = r.test().contains("/") ? r.test().substring(0, r.test().indexOf('/')) : ".";
            int[] c = byDir.computeIfAbsent(dir, k -> new int[4]);
            c[r.status().ordinal()]++;
            total[r.status().ordinal()]++;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%-32s %6s %6s %6s %7s%n", "directory", "pass", "fail", "skip", "pass%"));
        for (var e : byDir.entrySet()) {
            int[] c = e.getValue();
            if (c[0] + c[1] == 0) continue;
            sb.append(String.format("%-32s %6d %6d %6d %6.0f%%%n", e.getKey(), c[0], c[1], c[2],
                    100.0 * c[0] / (c[0] + c[1])));
        }
        sb.append(String.format("%-32s %6d %6d %6d %6.1f%%%n", "TOTAL", total[0], total[1], total[2],
                100.0 * total[0] / Math.max(1, total[0] + total[1])));
        int applicable = total[0] + total[1] + total[2];
        sb.append(String.format("(pass%% is of the tests run; %d of %d applicable tests run, %d skipped;"
                + " %d of the suite's %d tests do not apply to ocamlj)%n",
                total[0] + total[1], applicable, total[2], total[3], results.size()));
        return sb.toString();
    }

    public static Map<String, Integer> skipReasons(List<Result> results) {
        Map<String, Integer> counts = new TreeMap<>();
        for (Result r : results) {
            if (r.status() == Status.SKIP || r.status() == Status.NA) counts.merge(r.reason().replaceAll(" [a-z0-9_.-]+$", " *"), 1, Integer::sum);
        }
        return counts;
    }

    public static void main(String[] argv) throws Exception {
        String filter = null;
        Path report = null;
        for (int i = 0; i < argv.length; i++) {
            if (argv[i].equals("--report")) report = Path.of(argv[++i]);
            else filter = argv[i];
        }
        Path root = OCamlPrograms.ROOT;
        Path cache = Path.of(System.getProperty("user.home"), ".cache", "ocaml4j");
        Path suite = fetchSuite(cache);
        Path work = Files.createTempDirectory("ocamlj-testsuite-");
        List<String> ocamlc = OCamlPrograms.ocamlTool("ocamlc");
        List<String> ocamlrun = OCamlPrograms.ocamlTool("ocamlrun");
        if (ocamlc == null || ocamlrun == null) throw new IllegalStateException("OCaml 5.5 is not installed");
        int par = parallelism();
        TestsuiteRunner runner = new TestsuiteRunner(suite, work, ocamlc, ocamlrun, root.resolve("bin/ocamlj"));
        List<Result> results = runner.run(filter, par);
        List<String> lines = new ArrayList<>();
        for (Result r : results) lines.add(r.line());
        if (report != null) Files.write(report, lines);
        System.out.print(summary(results));
        System.out.println("skip reasons: " + skipReasons(results));
    }
}
