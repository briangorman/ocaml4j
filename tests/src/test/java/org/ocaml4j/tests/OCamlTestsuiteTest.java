package org.ocaml4j.tests;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Test layer 2: OCaml's own test suite.
 *
 * <p>Run with {@code mvn verify -Ptestsuite} (downloads the suite once into
 * ~/.cache/ocaml4j, takes a few minutes). Fails when a test that is not in
 * tests/testsuite/expected-failures.txt fails (a regression), or when a listed
 * test passes (update the list). {@code -Dtestsuite.update=true} rewrites the
 * list instead. The full per-test report is written to
 * tests/target/testsuite-results.txt.
 *
 * <p>{@code mvn verify -Ptestsuite-jvm} runs the tests compiled by ocamljc instead, against tests/testsuite/expected-failures-jvm.txt, reporting to
 * tests/target/testsuite-jvm-*.txt.
 */
class OCamlTestsuiteTest {
    @TempDir
    Path work;

    @Test
    void ocamlTestsuite() throws Exception {
        List<String> ocamlc = OCamlPrograms.requireTool("ocamlc");
        List<String> ocamlrun = OCamlPrograms.requireTool("ocamlrun");
        Path suite = TestsuiteRunner.fetchSuite(Path.of(System.getProperty("user.home"), ".cache", "ocaml4j"));
        int par = TestsuiteRunner.parallelism();
        TestsuiteRunner runner = new TestsuiteRunner(suite, work, ocamlc, ocamlrun,
                OCamlPrograms.ROOT.resolve("bin/ocamlj"));
        boolean jvm = "jvm".equals(System.getProperty("testsuite.backend"));
        String tag = jvm ? "testsuite-jvm" : "testsuite";
        if (jvm) runner.compiled(Path.of(script("backend/jstd.sh")), script("backend/corecp.sh"));
        List<TestsuiteRunner.Result> results = runner.run(null, par);

        List<String> lines = new ArrayList<>();
        for (TestsuiteRunner.Result r : results) lines.add(r.line());
        Path target = OCamlPrograms.ROOT.resolve("tests/target");
        Files.createDirectories(target);
        Files.write(target.resolve(tag + "-results.txt"), lines);
        String summary = TestsuiteRunner.summary(results);
        System.out.print(summary);
        Files.writeString(target.resolve(tag + "-summary.txt"), summary);

        Path listFile = OCamlPrograms.ROOT.resolve(
                jvm ? "tests/testsuite/expected-failures-jvm.txt" : "tests/testsuite/expected-failures.txt");
        if (!Files.exists(listFile)) Files.writeString(listFile, "# tests that fail when compiled by ocamljc\n");
        Set<String> expected = new TreeSet<>();
        Set<String> flaky = new TreeSet<>(); // "test.ml flaky": may pass or fail (timing-dependent)
        List<String> header = new ArrayList<>();
        for (String l : Files.readAllLines(listFile)) {
            if (l.startsWith("#")) header.add(l);
            else if (l.trim().endsWith(" flaky")) flaky.add(l.trim().replaceAll("\\s+flaky$", ""));
            else if (!l.isBlank()) expected.add(l.trim());
        }
        Set<String> failing = new TreeSet<>();
        Set<String> regressions = new TreeSet<>();
        Set<String> fixed = new TreeSet<>();
        Set<String> executed = new TreeSet<>();
        for (TestsuiteRunner.Result r : results) {
            if (r.status() == TestsuiteRunner.Status.PASS || r.status() == TestsuiteRunner.Status.FAIL) {
                executed.add(r.test());
            }
            if (r.status() == TestsuiteRunner.Status.FAIL) {
                failing.add(r.test());
                if (!expected.contains(r.test()) && !flaky.contains(r.test())) regressions.add(r.line());
            } else if (r.status() == TestsuiteRunner.Status.PASS && expected.contains(r.test())) {
                fixed.add(r.test());
            }
        }
        assertTrue(!executed.isEmpty(), "no upstream OCaml tests ran");
        Set<String> required = new TreeSet<>(expected);
        if (jvm && Boolean.getBoolean("testsuite.checkCoverage")) {
            Path coverage = OCamlPrograms.ROOT.resolve("tests/testsuite/expected-runnable-jvm.txt");
            for (String line : Files.readAllLines(coverage)) {
                if (!line.isBlank() && !line.startsWith("#")) required.add(line.strip());
            }
        }
        required.removeAll(executed);
        assertTrue(required.isEmpty(), "previously exercised tests missing or skipped:\n" + String.join("\n", required));
        if (Boolean.getBoolean("testsuite.update")) {
            List<String> out = new ArrayList<>(header);
            for (String f : failing) if (!flaky.contains(f)) out.add(f);
            for (String f : flaky) out.add(f + " flaky");
            Files.write(listFile, out);
            return;
        }
        assertTrue(regressions.isEmpty(), "new failures (regressions):\n" + String.join("\n", regressions));
        assertTrue(fixed.isEmpty(), "now passing, remove from expected-failures.txt:\n" + String.join("\n", fixed));
    }

    /** Runs one of backend/'s scripts (they cap their own processes) and returns its last line. */
    private static String script(String path) throws Exception {
        Process p = new ProcessBuilder(OCamlPrograms.ROOT.resolve(path).toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String out = new String(p.getInputStream().readAllBytes()).strip();
        if (p.waitFor() != 0) throw new IllegalStateException(path + " failed");
        return out.substring(out.lastIndexOf('\n') + 1);
    }
}
