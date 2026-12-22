from contextlib import redirect_stdout
from io import StringIO
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import peers
import run as bench


class BenchmarkValidation(unittest.TestCase):
    def run_sample(self, stderr, stdout="result", status=0):
        command = [
            sys.executable, "-c",
            f"import sys; print({stdout!r}); sys.stderr.write({stderr!r}); sys.exit({status})",
        ]
        with patch.object(bench, "CAP", []):
            return bench.run(command, 2, workload="example", language="Scala 3")

    def test_accepts_complete_run(self):
        output, times, _ = self.run_sample("warning\niter 1 10.5\niter 2 5.25\n")
        self.assertEqual(output, "result\n")
        self.assertEqual(times, [10.5, 5.25])

    def test_rejects_truncated_or_extra_samples(self):
        for timing in ("iter 1 10\n", "iter 1 10\niter 2 5\niter 3 4\n"):
            with self.subTest(timing=timing), self.assertRaisesRegex(
                RuntimeError, "example.*Scala 3.*expected 2 timing samples"
            ):
                self.run_sample(timing)

    def test_rejects_invalid_iteration_and_duration(self):
        for timing in ("iter 1 10\niter 1 5\n", "iter 1 10\niter 2 NaN\n"):
            with self.subTest(timing=timing), self.assertRaisesRegex(
                RuntimeError, "example.*Scala 3.*invalid timing"
            ):
                self.run_sample(timing)

    def test_rejects_failure_with_context(self):
        with self.assertRaisesRegex(RuntimeError, "example.*Scala 3.*status 9"):
            self.run_sample("broken\n", status=9)

    def test_rejects_output_mismatch(self):
        with self.assertRaisesRegex(RuntimeError, "example.*Scala 3.*output differs from ocamlopt"):
            bench.check_output("actual", "expected", workload="example", language="Scala 3")

    def test_peer_forks_check_every_output_and_report_process_spread(self):
        with patch.object(bench, "run", side_effect=[
            ("same", [9.0, 2.0], 0.1), ("same", [10.0, 6.0], 0.2),
        ]) as run:
            reference, timing = peers.measure(
                ["program"], 2, 2, workload="example", language="Scala 3",
                environment={"BENCH_WORKERS": "4"},
            )
        self.assertEqual(reference, "same")
        self.assertEqual(timing, (4.0, 2.0, 6.0))
        self.assertEqual(run.call_args.kwargs["environment"], {"BENCH_WORKERS": "4"})
        with patch.object(bench, "run", side_effect=[
            ("same", [1.0], 0.1), ("different", [1.0], 0.1),
        ]), self.assertRaisesRegex(RuntimeError, "example.*Scala 3.*output differs"):
            peers.measure(["program"], 1, 2, workload="example", language="Scala 3")

    @unittest.skipUnless(sys.platform in ("linux", "darwin") and Path("/usr/bin/time").is_file(),
                         "cold metrics require system time")
    def test_peer_cold_process_checks_output_and_measures_wall_time_and_memory(self):
        cmd = [sys.executable, "-c", "import os; print(os.environ['BENCH_ITERS'])"]
        with patch.object(bench, "CAP", []):
            middle, low, high, rss = peers.measure_cold(
                cmd, 1, workload="example", language="test", environment={}, reference="1\n",
            )
        self.assertGreater(middle, 0)
        self.assertEqual((low, high), (middle, middle))
        self.assertGreater(rss, 0)

    def test_peer_table_stays_unpublished_when_a_later_peer_differs(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            markdown = root / "published.md"
            markdown.write_text("prior results\n")
            command = ["peers.py", "--only", "fib,nbody", "--iters", "2", "--md", str(markdown)]
            stdout = StringIO()

            def sample(cmd, iters, *, workload, language, environment):
                return ("wrong" if workload == "nbody" and language == "clojure" else "result",
                        [1.0, 1.0], 1.0)

            with (patch.object(sys, "argv", command), patch.object(peers, "ROOT", root),
                  patch.object(peers, "peers_cp", return_value="peers-classes"),
                  patch.object(bench, "standard_library", return_value=root / "jstd"),
                  patch.object(bench, "core_classpath", return_value="core"),
                  patch.object(bench, "checked"), patch.object(bench, "run", side_effect=sample),
                  redirect_stdout(stdout), self.assertRaisesRegex(RuntimeError, "nbody.*clojure.*output differs")):
                peers.main()

            self.assertEqual(stdout.getvalue(), "")
            self.assertEqual(markdown.read_text(), "prior results\n")


class StandardLibraryCache(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.backend = self.root / "backend"
        self.backend.mkdir()
        for name in ("jstd.sh", "jstd.py", "scanf.patch"):
            shutil.copy2(bench.ROOT / "backend" / name, self.backend / name)
        self.sources = self.root / "sources/stdlib"
        self.sources.mkdir(parents=True)
        (self.sources / "sys.ml").write_text("let sys = 1\n")
        scripts = self.root / "scripts"
        scripts.mkdir()
        tools = self.root / "tools"
        tools.mkdir()
        self.write_executable(tools / "java", "#!/bin/sh\nexit 0\n")
        self.runtime = self.root / "core.jar"
        self.runtime.touch()
        self.compiler = tools / "ocamljc"
        shutil.copy(shutil.which("true"), self.compiler)  # omit macOS system file flags
        self.write_executable(scripts / "capped.sh", '#!/bin/sh\nshift 4\nexec "$@"\n')
        self.write_executable(
            self.backend / "stdlib.sh",
            '#!/bin/sh\nif [ "$1" = --source-dir ]; then echo "$TEST_SOURCE"; exit; fi\n'
            'mkdir -p "$1"\necho build >> "$TEST_LOG"\necho Stdlib > "$1/stdlib.units"\n'
            'touch "$1/M_Stdlib.java"\n',
        )
        (self.backend / "prims.sh").touch()
        self.write_executable(
            self.backend / "corecp.sh", '#!/bin/sh\necho "$TEST_CORE"\n'
        )
        self.write_executable(
            tools / "javac",
            '#!/bin/sh\nif [ "${FAIL_JAVAC:-}" = 1 ]; then exit 7; fi\ntouch "$3/M_Stdlib.class"\n',
        )
        self.log = self.root / "builds"
        self.std = self.root / "nested/jstd"
        self.env = dict(
            os.environ, PATH=f"{tools}:{os.environ['PATH']}", JSTD=str(self.std),
            OCAMLJC=str(self.compiler), OCAMLJC_FLAGS="",
            TEST_LOG=str(self.log), TEST_SOURCE=str(self.sources), TEST_CORE=str(self.runtime),
        )

    def write_executable(self, path, code):
        path.write_text(code)
        path.chmod(0o755)

    def jstd(self, **env):
        return subprocess.run(
            [str(self.backend / "jstd.sh")], env={**self.env, **env},
            capture_output=True, text=True,
        )

    def assert_build_count(self, count):
        self.assertEqual(self.log.read_text().splitlines(), ["build"] * count)

    def test_reuse_and_invalidation(self):
        first = self.jstd()
        self.assertEqual(first.returncode, 0, first.stderr)
        generation = Path(first.stdout.strip())
        self.assertEqual(generation, self.std.resolve())
        self.assertNotEqual(generation, self.std)
        first_key = (generation / "classes/.done").read_text()
        self.assertEqual(self.jstd().returncode, 0)
        self.assert_build_count(1)
        with self.compiler.open("ab") as compiler:
            compiler.write(b"changed build")
        self.assertEqual(self.jstd().returncode, 0)
        self.assert_build_count(2)
        self.assertNotEqual(generation, self.std.resolve())
        self.assertEqual((generation / "classes/.done").read_text(), first_key)
        self.assertEqual(self.jstd(OCAMLJC_FLAGS="-O3").returncode, 0)
        self.assert_build_count(3)
        self.assertEqual(self.jstd(OCAMLJC_FLAGS="-O3").returncode, 0)
        self.assert_build_count(3)
        (self.sources / "sys.ml").write_text("let sys = 2\n")
        self.assertEqual(self.jstd(OCAMLJC_FLAGS="-O3").returncode, 0)
        self.assert_build_count(4)

    def test_standard_library_patch_invalidates_the_generation(self):
        patch_file = self.backend / "scanf.patch"
        patch_file.write_text("first version\n")
        first = self.jstd()
        self.assertEqual(first.returncode, 0, first.stderr)
        patch_file.write_text("second version\n")
        second = self.jstd()
        self.assertEqual(second.returncode, 0, second.stderr)
        self.assertNotEqual(first.stdout, second.stdout)
        self.assert_build_count(2)

    def test_class_generation_can_skip_javac_and_switch_modes(self):
        script = self.backend / "stdlib.sh"
        script.write_text(script.read_text().replace('touch "$1/M_Stdlib.java"', """
if [ "$OCAMLJ_EMITTER" = direct ]; then
    mkdir "$1/classes"
    touch "$1/classes/M_Stdlib.class"
else
    touch "$1/M_Stdlib.java"
fi"""))
        direct = self.jstd(OCAMLJ_EMITTER="direct", FAIL_JAVAC="1")
        java = self.jstd(OCAMLJ_EMITTER="java")
        for result in (direct, java):
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertTrue((Path(result.stdout.strip()) / "classes/M_Stdlib.class").exists())
        self.assert_build_count(2)

    def test_failed_build_is_retried(self):
        self.assertNotEqual(self.jstd(FAIL_JAVAC="1").returncode, 0)
        self.assertFalse((self.std / "classes/.done").exists())
        self.assertEqual(self.jstd().returncode, 0)
        self.assertTrue((self.std / "classes/.done").is_file())
        self.assert_build_count(2)

    def test_failed_rebuild_preserves_previous_build(self):
        self.assertEqual(self.jstd().returncode, 0)
        marker = self.std / "classes/.done"
        key = marker.read_text()
        self.assertNotEqual(self.jstd(OCAMLJC_FLAGS="-O3", FAIL_JAVAC="1").returncode, 0)
        self.assertEqual(marker.read_text(), key)
        self.assertEqual(self.jstd().returncode, 0)
        self.assert_build_count(2)

    def test_can_select_an_earlier_generation_without_rebuilding(self):
        first = self.jstd()
        second = self.jstd(OCAMLJC_FLAGS="-O3")
        third = self.jstd()
        for result in (first, second, third):
            self.assertEqual(result.returncode, 0, result.stderr)
        self.assertNotEqual(first.stdout, second.stdout)
        self.assertEqual(first.stdout, third.stdout)
        self.assertEqual(Path(first.stdout.strip()), self.std.resolve())
        self.assert_build_count(2)

    def test_migrates_legacy_directory_without_discarding_its_files(self):
        self.std.mkdir(parents=True)
        (self.std / "preserved").write_text("previous generation")
        result = self.jstd()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(self.std.is_symlink())
        old = list(self.std.with_name("jstd.generations").glob("legacy-*/stdlib/preserved"))
        self.assertEqual([p.read_text() for p in old], ["previous generation"])

    def test_self_hosted_classes_invalidate_an_unchanged_launcher(self):
        classes = self.compiler.parent / "classes"
        runtime_classes = self.root / "compiler-stdlib/classes"
        classes.mkdir()
        runtime_classes.mkdir(parents=True)
        self.write_executable(
            self.compiler,
            "#!/usr/bin/env bash\n"
            "# ocamljc compiled to Java classes (backend/selfhost.sh); flags as ocamljc.exe's.\n"
            f'exec java -cp "{self.runtime}:{runtime_classes}:{classes}" Main "$@"\n',
        )
        main = classes / "Main.class"
        main.write_bytes(b"first")
        self.assertEqual(self.jstd().returncode, 0)
        main.write_bytes(b"second")
        self.assertEqual(self.jstd().returncode, 0)
        self.assert_build_count(2)
        (runtime_classes / "Stdlib.class").write_bytes(b"support")
        self.assertEqual(self.jstd().returncode, 0)
        self.assert_build_count(3)

    def test_unrecognized_wrapper_is_rebuilt(self):
        self.write_executable(self.compiler, "#!/bin/sh\nexec true\n")
        self.assertEqual(self.jstd().returncode, 0)
        self.assertEqual(self.jstd().returncode, 0)
        self.assert_build_count(2)

    def test_concurrent_builds_share_destination(self):
        cmd = [str(self.backend / "jstd.sh")]
        with subprocess.Popen(cmd, env=self.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as first:
            second = self.jstd()
            stdout, stderr = first.communicate()
        self.assertEqual(first.returncode, 0, stderr)
        self.assertEqual(second.returncode, 0, second.stderr)
        self.assertEqual(stdout.decode(), second.stdout)
        self.assert_build_count(1)


if __name__ == "__main__":
    unittest.main()
