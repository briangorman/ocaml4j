#!/usr/bin/env python3
"""OCaml/JVM M8 benchmark. Run from a sourced env.sh after Maven package."""

import argparse
import os
from pathlib import Path
from statistics import median
import subprocess
import tempfile
import zipfile
from time import perf_counter

ROOT = Path(__file__).resolve().parents[2]
CAP = [str(ROOT / "scripts/capped.sh"), "-m", "6G", "-t", "180"]
OCAMLJ = str(ROOT / "bin/ocamlj")


def command(args, work, *, timed=False):
    start = perf_counter()
    result = subprocess.run(CAP + args, cwd=work, check=True, stdout=subprocess.PIPE, text=True)
    elapsed = perf_counter() - start
    return (result.stdout, elapsed) if timed else result.stdout


def sample(work, launcher, name, *, extra=(), count=12):
    output, elapsed = command(launcher + [name, str(count), *extra], work, timed=True)
    rows = [line.split() for line in output.splitlines()]
    checksums = {int(checksum) for checksum, _ in rows}
    if len(rows) != count or len(checksums) != 1:
        raise ValueError(f"Unexpected benchmark output from {launcher}: {output}")
    return checksums.pop(), median(float(duration) for _, duration in rows[-5:]), elapsed


def startup(work, args, expected):
    times = []
    for _ in range(5):
        result, elapsed = command(args, work, timed=True)
        if result != expected:
            raise ValueError(f"Unexpected startup output: {result!r}")
        times.append(elapsed)
    return median(times)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--effects", action="store_true", help="also measure effects on both backends")
    parser.add_argument("--uberjar", type=Path, help="hello-world uberjar with stdout 'Hello, world!'")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="ocamlj-bench-") as temporary:
        work = Path(temporary)
        (work / "workloads.ml").write_bytes(Path(__file__).with_name("workloads.ml").read_bytes())
        (work / "hello.ml").write_text('let () = print_endline "Hello, world!"\n')
        command(["ocamlc", "-o", "hello.byte", "hello.ml"], work)
        command(["ocamlc", "-I", "+unix", "unix.cma", "-o", "workloads.byte", "workloads.ml"], work)
        command(["ocamlopt", "-I", "+unix", "unix.cmxa", "-o", "workloads.native", "workloads.ml"], work)
        native = ["./workloads.native"]
        byte = ["ocamlrun", "workloads.byte"]
        jvm = [OCAMLJ, "workloads.byte"]

        print("Warm median (ms per workload), then JVM ratios", flush=True)
        print(f"{'workload':<10} {'native':>9} {'bytecode':>9} {'JVM':>9} {'JVM/native':>12} {'JVM/byte':>10}")
        for name in ("fib", "loop", "mutual", "list", "table"):
            results = [sample(work, cmd, name) for cmd in (native, byte, jvm)]
            if len({checksum for checksum, _, _ in results}) != 1:
                raise ValueError(f"Checksum mismatch on {name}: {results}")
            _, (n, b, j), _ = zip(*results)
            print(f"{name:<10} {n*1000:9.3f} {b*1000:9.3f} {j*1000:9.3f} {j/n:12.2f} {j/b:10.2f}", flush=True)

        hello = "Hello, world!\n"
        cold_byte = startup(work, ["ocamlrun", "hello.byte"], hello)
        cold_jvm = startup(work, [OCAMLJ, "hello.byte"], hello)
        print(f"Cold hello median: ocamlrun {cold_byte:.3f}s, JVM {cold_jvm:.3f}s ({cold_jvm/cold_byte:.1f}x)")
        for cmd, label in ((byte, "ocamlrun"), (jvm, "JVM")):
            cold_fib = median(sample(work, cmd, "fib", count=1)[2] for _ in range(3))
            print(f"Cold fib median ({label}): {cold_fib:.3f}s")
        if args.uberjar:
            jar = str(args.uberjar.resolve())
            with zipfile.ZipFile(jar) as archive:
                manifest = archive.read("META-INF/MANIFEST.MF").decode().splitlines()
            main_class = next(line.split(": ", 1)[1] for line in manifest if line.startswith("Main-Class: "))
            java = str(Path(os.environ["JAVA_HOME"]) / "bin/java")
            vm = [java, "-Xmx1g", "--sun-misc-unsafe-memory-access=allow"]
            # GraalVM can disable optimized module handling while still using the archive.
            # Verify an application class actually loads from it before measuring startup.
            cds = vm + ["-Xlog:cds=off"]
            launch = vm + ["-jar", jar]
            print(f"Uberjar hello median: {startup(work, launch, hello):.3f}s")
            archive = work / "hello.jsa"
            command(cds + [f"-XX:ArchiveClassesAtExit={archive}", "-jar", jar], work)
            cached = cds + ["-Xshare:on", f"-XX:SharedArchiveFile={archive}"]
            log = work / "classes.log"
            command(cached + [f"-Xlog:class+load=info:file={log}", "-jar", jar], work)
            if f"] {main_class} source: shared objects file" not in log.read_text():
                raise ValueError(f"AppCDS did not load {main_class} from the archive")
            print(f"Uberjar hello with AppCDS median: {startup(work, cached + ['-jar', jar], hello):.3f}s")

        if args.effects:
            print("Effects median (microseconds per operation)")
            unwind = [OCAMLJ, "--fibers=unwind", "workloads.byte"]
            for name, depth in (("setup", ()), *(("effects", (str(n),)) for n in (0, 8, 32))):
                results = [sample(work, cmd, name, extra=depth) for cmd in (native, byte, jvm, unwind)]
                if len({checksum for checksum, _, _ in results}) != 1:
                    raise ValueError(f"Checksum mismatch on {name} {depth}: {results}")
                micros = [duration * 1e6 / (1000 if name == "setup" else 500) for _, duration, _ in results]
                print(f"{name} {' '.join(depth)}: " + ", ".join(
                    f"{label} {duration:.2f}" for label, duration in zip(
                        ("native", "bytecode", "continuation", "unwind"), micros)))


if __name__ == "__main__":
    main()
