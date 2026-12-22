#!/usr/bin/env python3
"""M15 benchmarks: OCaml compiled to JVM classes by ocamljc against ocamlopt (and Java versions
where java/NAME.java exists). Programs: the interpreter suite's (tests/bench/suite/programs) plus
programs/ here. Usage: backend/bench/run.py [--iters 12] [--only a,b] [--std DIR] [--tag NAME]
OCAMLJC and OCAMLJC_FLAGS select the ocamljc build and its flags (backend/jc.sh).
Every process runs under scripts/capped.sh."""
import argparse, json, math, os, shutil, statistics, subprocess, time
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
SUITE = ROOT / "tests/bench/suite"
SWITCH = os.environ.get("OCAMLJ_BENCH_SWITCH", "ocamlj-compat")
CAP = [str(ROOT / "scripts/capped.sh"), "-m", "8G", "-t", "1800"]
JAVA_FLAGS = ["--enable-native-access=ALL-UNNAMED", "--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED",
              "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "-Xmx4g"]


def opam(*args):
    return ["opam", "exec", f"--switch={SWITCH}", "--", *args]


def checked(cmd, *, workload, language, stage, **kwargs):
    label = f"{workload} ({language}, {stage})"
    try:
        result = subprocess.run(cmd, capture_output=True, text=True, **kwargs)
    except OSError as exc:
        raise RuntimeError(f"{label}: {exc}") from exc
    if result.returncode != 0:
        details = (result.stdout + result.stderr).strip()[-2000:]
        raise RuntimeError(f"{label}: exited with status {result.returncode}\n{details}")
    return result


def core_classpath():
    return checked([str(ROOT / "backend/corecp.sh")], workload="benchmark suite",
                   language="ocamljc", stage="runtime classpath").stdout.strip()


def standard_library(path):
    if path is None or not (path / "stdlib.units").is_file():
        env = None if path is None else dict(os.environ, JSTD=str(path.resolve()))
        result = checked([str(ROOT / "backend/jstd.sh")], env=env, workload="benchmark suite",
                         language="ocamljc", stage="standard library build")
        path = Path(result.stdout.strip())
    path = path.resolve()
    if not (path / "stdlib.units").is_file() or not (path / "classes").is_dir():
        raise RuntimeError(f"benchmark suite (ocamljc): incomplete standard library at {path}")
    return path


def run(cmd, iters, *, workload, language, environment=None):
    env = dict(os.environ, **(environment or {}))
    env["BENCH_ITERS"] = str(iters)
    t0 = time.monotonic()
    result = checked(CAP + cmd, env=env, workload=workload, language=language, stage="run")
    wall = time.monotonic() - t0
    return result.stdout, timings(result.stderr, iters, workload=workload, language=language), wall


def timings(stderr, iters, *, workload, language):
    label = f"{workload} ({language})"
    lines = [line for line in stderr.splitlines() if line.startswith("iter ")]
    if len(lines) != iters:
        raise RuntimeError(f"{label}: expected {iters} timing samples, got {len(lines)}")
    times = []
    for expected, line in enumerate(lines, start=1):
        try:
            _, iteration, duration = line.split()
            time_ms = float(duration)
            if int(iteration) != expected or not math.isfinite(time_ms) or time_ms < 0:
                raise ValueError()
        except ValueError:
            raise RuntimeError(f"{label}: invalid timing sample {expected}: {line!r}") from None
        times.append(time_ms)
    return times


def check_output(output, reference, *, workload, language):
    if output != reference:
        raise RuntimeError(f"{workload} ({language}): output differs from ocamlopt"
                           f"\n  expected {reference[:300]!r}\n  got      {output[:300]!r}")


def selected_programs(parser, all_names, only, iters):
    if iters < 1:
        parser.error("--iters must be positive")
    if not only:
        return list(all_names)
    requested = set(only.split(","))
    unknown = requested.difference(all_names)
    if unknown:
        parser.error("unknown benchmark: " + ", ".join(sorted(unknown)))
    return [name for name in all_names if name in requested]


def ratio(actual, reference):
    return f"{actual / reference:.2f}x" if reference else "n/a"


def steady(times):
    return statistics.median(times[len(times) // 2:])


def fixture_environment(workload, directory):
    if workload != "jsoncli":
        return {}
    path = directory / "records.jsonl"
    with path.open("w", encoding="utf-8") as output:
        for i in range(12_000):
            record = {"group": (i * 17 + i // 31) % 32, "score": (i * 19 + i // 7) % 101,
                      "active": i % 7 < 4}
            print(json.dumps(record, separators=(",", ":")), file=output)
    return {"BENCH_JSON_INPUT": str(path)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--iters", type=int, default=12)
    ap.add_argument("--only", default="")
    ap.add_argument("--std", type=Path, help="compiled standard library directory")
    ap.add_argument("--tag", default="", help="name of this configuration's build directory")
    a = ap.parse_args()
    progs = {p.stem: p for p in (SUITE / "programs").glob("*.ml")}
    progs.update({p.stem: p for p in (HERE / "programs").glob("*.ml")})
    names = selected_programs(ap, sorted(progs), a.only, a.iters)
    out = ROOT / ("backend/_build/bench" + (f"-{a.tag}" if a.tag else ""))
    out.mkdir(parents=True, exist_ok=True)
    std = standard_library(a.std)
    core = core_classpath()
    checked(CAP + opam("ocamlopt", "-c", "-I", "+unix", "-o", str(out / "bench.cmx"),
                       str(SUITE / "bench.ml")),
            workload="benchmark suite", language="ocamlopt", stage="compile driver")
    rows = []
    for n in names:
        d = out / n
        if d.exists():
            shutil.rmtree(d)
        d.mkdir()
        src = d / f"b_{n}.ml"
        shutil.copyfile(progs[n], src)
        nat = d / f"{n}.exe"
        checked(CAP + opam("ocamlopt", "-I", str(out), "-I", "+unix", "unix.cmxa", str(out / "bench.cmx"),
                           str(src), "-o", str(nat)),
                cwd=d, workload=n, language="ocamlopt", stage="compile")
        shutil.copyfile(HERE / "bench.ml", d / "bench.ml")
        checked([str(ROOT / "backend/jc.sh"), str(std), str(d / "jvm"), str(d / "bench.ml"), str(src)],
                workload=n, language="ocamljc", stage="compile")
        environment = fixture_environment(n, d)
        o_nat, t_nat, _ = run([str(nat)], a.iters, workload=n, language="ocamlopt", environment=environment)
        cp = f"{core}:{std / 'classes'}:{d / 'jvm/classes'}"
        o_j, t_j, _ = run(["java", *JAVA_FLAGS, "-cp", cp, "Main"], a.iters,
                          workload=n, language="ocamljc", environment=environment)
        check_output(o_j, o_nat, workload=n, language="ocamljc")
        java_src = HERE / "java" / f"{n}.java"
        jv = f"{'':>9} {'':>9}"
        if java_src.exists():
            jd = d / "java"
            jd.mkdir()
            checked(CAP + ["javac", "-d", str(jd), str(java_src)], workload=n, language="Java", stage="compile")
            o_java, t_java, _ = run(["java", "-Xmx4g", "-cp", str(jd), n], a.iters,
                                   workload=n, language="Java", environment=environment)
            check_output(o_java, o_nat, workload=n, language="Java")
            jv = f"{steady(t_java):9.1f} {ratio(steady(t_j), steady(t_java)):>9}"
        rows.append(f"{n:<13} {steady(t_nat):9.1f} {steady(t_j):9.1f} "
                    f"{ratio(steady(t_j), steady(t_nat)):>8} {jv} {t_j[0]:9.1f}")

    print(f"{'program':<13} {'ocamlopt':>9} {'jvm':>9} {'jvm/opt':>8} {'java':>9} {'jvm/java':>9} {'jvm 1st':>9}"
          f"   (ms; steady = median of last {a.iters - a.iters // 2})")
    print("\n".join(rows))


if __name__ == "__main__":
    try:
        main()
    except RuntimeError as error:
        raise SystemExit(str(error)) from None
