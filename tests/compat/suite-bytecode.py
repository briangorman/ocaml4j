"""Adapt upstream Dune test launchers to load dynamic stubs on ocaml4j."""
import re
import sys
from pathlib import Path

package, runner = sys.argv[1:3]

if package in {"bigstringaf", "pcre2", "uri", "ctypes-foreign"}:
    for path in Path(".").rglob("dune"):
        original = path.read_text()
        stanzas = re.split(r"(?=^\()", original, flags=re.MULTILINE)
        for index, stanza in enumerate(stanzas):
            match = re.match(r"\(test\n +\(name ([\w-]+)\)", stanza)
            if not match:
                continue
            launch = f'(run "{runner}" %{{dep:{match[1]}.bc}}'
            mode = "\n (modes byte)"
            if "(run %{test}" in stanza:
                stanzas[index] = stanza[:match.end()] + mode + stanza[match.end():].replace(
                    "(run %{test}", launch
                )
            elif "(action" not in stanza:
                stanzas[index] = stanza[:match.end()] + mode + f"\n (action {launch}))" + stanza[match.end():]
        edited = "".join(stanzas)
        if edited != original:
            path.write_text(edited)
elif package == "sqlite3":
    path = Path("test/dune")
    text = path.read_text().replace(
        "(name sqlite3_test)", "(name sqlite3_test)\n (modules (:standard \\ suite suite_init))"
    )
    # The upstream threading cases fork only to isolate each test and enforce
    # a deadline. Give each case its own JVM instead, with the same assertions.
    threading = Path("test/test_threading.ml")
    threading_source, fork_tests = threading.read_text().split("let wait_for_child ", 1)
    cases = re.findall(
        r'let%test_unit "([^"]+)" =\n.*?\n        (run_\w+) \(\);\n',
        fork_tests,
        flags=re.DOTALL,
    )
    if len(cases) != fork_tests.count("let%test_unit "):
        raise SystemExit("unrecognized SQLite threading test launcher")
    threading.write_text(threading_source + "\n".join(
        f'let%test_unit "{name}" = {body} ()' for name, body in cases
    ))
    launcher = (
        f'(run "{runner}" %{{dep:suite.bc}} inline-test-runner sqlite3_test '
        '-source-tree-root %{workspace_root} -diff-cmd - -show-counts'
    )
    ordinary_files = sorted(p.name for p in Path("test").glob("test_*.ml") if p != threading)
    ordinary_tests = " ".join(f"-only-test test/{name}" for name in ordinary_files)
    threading_runs = "\n".join(
        f'   (setenv OCAMLJ_SUITES_TIMEOUT 30 {launcher} -matching "{name}"))'
        for name, _ in cases
    )
    path.write_text("(env (_ (inline_tests enabled)))\n" + text + f"""
(library
 (name suite_init)
 (modules suite_init)
 (library_flags -linkall)
 (libraries base ppx_inline_test.runtime-lib))

(executable
 (name suite)
 (modules suite)
 (modes byte)
 (link_flags -linkall)
 (libraries suite_init sqlite3_test))

(rule
 (alias runtest-jvm)
 (action
  (progn
   {launcher} {ordinary_tests})
{threading_runs})))
""")
    Path("test/suite.ml").write_text("let () = Ppx_inline_test_lib.exit ()\n")
    Path("test/suite_init.ml").write_text("""let () =
  if not Base.Exported_for_specific_uses.am_testing then
    match Ppx_inline_test_lib.init (Array.to_list Sys.argv) with
    | Ok None -> ()
    | Ok (Some message) -> print_endline message; exit 0
    | Error message -> prerr_endline message; exit 1
""")
elif package in {"angstrom", "cstruct", "digestif"}:
    paths = {
        "angstrom": [Path("lib_test/dune")],
        "cstruct": [Path("lib_test/dune")],
        "digestif": list(Path("test").glob("*/dune")) + [Path("fuzz/dune")],
    }
    for path in paths[package]:
        text = path.read_text()
        text = re.sub(r"^\(executables?\n", r"\g<0> (modes byte)\n", text, flags=re.MULTILINE)
        text = text.replace(".exe", ".bc")
        text = text.replace("(run ", f'(run "{runner}" ')
        # When an action no longer runs the executable directly, declare its file dependency.
        text = re.sub(r"\./([\w-]+\.bc)", r"%{dep:\1}", text)
        path.write_text(text)
elif package in {"base", "core"}:
    # Jane Street packages ship their inline tests without the (inline_tests) stanza, and
    # dune links inline test runners with the C runtime built in. Build the test library in a
    # separate workspace instead, with a plain bytecode runner:
    #  - [Base_am_testing] (base's weak C stub returns false) comes from a small stub library
    #    linked first, as ppx_inline_test's static runner library provides it in dune's runner;
    #  - test modules that need libraries Jane Street does not publish on opam are left out.
    import shutil

    workspace = Path(sys.argv[3])
    base_source = Path(sys.argv[4]) if len(sys.argv) > 4 else Path(".")
    tests = {"base": Path("test"), "core": Path("core/test")}[package]
    unpublished = {
        # sexp_grammar_validation, base_container_tests
        "base": "test_int_conversions test_sexpable test_base_containers_mono test_base_containers_poly",
        # sexp_grammar_validation, expect_test_patterns, ppx_bin_and_sexp_digest
        "core": "test_nothing binable_and_sexpable_unit_tests test_blang test_day_of_week "
        "test_host_and_port test_month test_time_ns test_float test_bigstring test_int63 "
        "test_sexp test_percent",
    }[package]
    shutil.copytree(tests, workspace / "test", ignore=shutil.ignore_patterns("helpers", "allocation", "map_full_interface"))
    shutil.copy("dune-project", workspace / "dune-project")
    shutil.copytree(base_source / "test/helpers", workspace / "helpers")
    stub = workspace / "am_testing"
    stub.mkdir()
    (stub / "dune").write_text("(library\n (name am_testing)\n (foreign_stubs (language c) (names am_testing_stubs)))\n")
    (stub / "am_testing.ml").write_text("")
    (stub / "am_testing_stubs.c").write_text(
        "#include <caml/mlvalues.h>\nvalue Base_am_testing(value unit) { (void)unit; return Val_true; }\n"
    )
    dune = workspace / "test/dune"
    text = dune.read_text()
    name = f"{package}_test"
    text = text.replace(
        f" (name {name})\n",
        f" (name {name})\n (modules (:standard \\ suite {unpublished}))\n (inline_tests (modes byte))\n",
    )
    for library in ["base_container_tests", "sexp_grammar_validation", "expect_test_patterns"]:
        text = re.sub(rf"\s+{library}\b", "", text)
    text = text.replace(" (preprocessor_deps ../src/config.h)\n", "")
    text = text.replace(" ppx_bin_and_sexp_digest)", ")")
    if package == "base":
        text = text.replace("(libraries base ", "(libraries base core ")  # test_globalize_lib opens Core
    if "(inline_tests (modes byte))" not in text:
        raise SystemExit(f"unrecognized test library in {tests}/dune")
    dune.write_text("(env (_ (inline_tests enabled)))\n" + text + f"""
(executable
 (name suite)
 (modules suite)
 (modes byte)
 (link_flags -linkall)
 (libraries am_testing {name} ppx_expect.evaluator))
""")
    (workspace / "test/suite.ml").write_text("let () = Ppx_inline_test_lib.exit ()\n")
else:
    raise SystemExit(f"no bytecode test adapter for {package}")
