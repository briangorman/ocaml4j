"""Closed-workload experiments only. Clone generated workers, leaving generic ABI intact."""
import argparse
import csv
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import run as bench


def specialize(src, is_map, version):
    if version == "control":
        return src
    node = version != "args"
    key = version in ("key", "value", "compact", "checks")
    value = is_map and version in ("value", "compact", "checks")
    fields = ["Object", "long" if key else "Object"]
    if is_map:
        fields.append("long" if value else "Object")
    fields.extend(["Object", "long"])
    clones = []
    if node:
        params = ", ".join(f"{t} f{i}" for i, t in enumerate(fields))
        if version in ("compact", "checks"):
            height = f"f{len(fields)-1}"
            compact = params.replace(f"long {height}", f"int {height}")
            args = ", ".join([f"f{i}" for i in range(len(fields)-1)] + ["(int)" + height])
            clones.append(f"private record Node({compact}) {{ Node({params}) {{ this({args}); }} }}")
        else:
            clones.append(f"private record Node({params}) {{}}")
    # Only add and lookup are reached from the timed loops. The two traversals
    # after them must see the same layout. Keep their generic callback ABI.
    methods = ["add", "find_opt" if is_map else "mem"]
    if node:
        methods += ["create", "bal", "fold", "cardinal"]
    names = {}
    for method in methods:
        suffix = {"find_opt": "_o", "mem": "$u", "cardinal": "$u"}.get(method, "")
        pattern = (r"^public static (?:Object|long) (caml\w+\$2e" + method +
                   r"_\d+" + re.escape(suffix) + r")\([^\n]+\{\n.*?^\}\n\n")
        found = re.search(pattern, src, re.M | re.S)
        if not found:
            raise ValueError(method)
        name = found[1]
        names[name] = "probe_" + method
        body = found[0]
        if method in ("add", "find_opt", "mem"):
            body = body.replace("Object x_1,", "long x_1,").replace("((Long) x_1).longValue()", "x_1")
        if node:
            body = body.replace(f"new Block{len(fields)}(0, ", "new Node(")
            if key:
                body = re.sub(r"Object ([xv]_2),", r"long \1,", body)
                body = re.sub(r"\(\(Long\) \(\(Object\) (v_\d+)\)\).longValue\(\)", r"\1", body)
            if value:
                body = body.replace("Object data_2,", "long data_2,").replace("Object d_3,", "long d_3,")
            if not key:
                body = body.replace("Rt.fi1(param_2)", "((Long) Rt.f1(param_2)).longValue()")
            if method in ("add", "bal"):
                for var, idx in re.findall(r"Object (\w+) = Rt.f(\d)\(", body):
                    if fields[int(idx)] == "long":
                        body = body.replace(f"Object {var} =", f"long {var} =").replace(f"\n{var} = null;", "")
            body = re.sub(r"Rt.fi?(\d)\((?:\(\(Object\) (\w+)\)|(\w+))\)",
                          lambda m: f"((Node){m[2] or m[3]}).f{m[1]}", body)
            if re.search(r"Rt\.fi?\d\(", body):
                raise ValueError("unhandled access in " + method)
        if version == "checks" and method == "add":
            body, n = re.subn(r"if \((r\d+) instanceof OCamlException\) return \1;", "", body)
            if n != 2:
                raise ValueError("expected two checks in add")
        clones.append(body)
    # Redirect calls only in the benchmark loop and cloned workers.
    start = src.rindex("public static ", 0, src.index("199999L"))
    end = src.index("\n}\n\n", start)
    loop = src[start:end]
    for old, new in names.items():
        loop = loop.replace(old + "(", new + "(")
        clones = [c.replace(old + "(", new + "(") for c in clones]
    loop, n = re.subn(r"(probe_\w+\()Long.valueOf\((t\d+)\)", r"\1\2", loop)
    if n != 2:
        raise ValueError("expected both key arguments")
    if value:
        loop, n = re.subn(r"(probe_add\(t\d+, )Long.valueOf\(\(\(long\) (i_\d+)\)\)", r"\1\2", loop)
        if n != 1:
            raise ValueError("expected the map payload")
    return src[:start] + "\n".join(clones) + loop + src[end:]


def build(tmp, kind, cp, std, focus):
    src = HERE.parent / "programs/mapfunctor.ml" if kind == "map" else HERE / "setfunctor.ml"
    shutil.copy(src, tmp / "tree.ml")
    shutil.copy(HERE.parent / "bench.ml", tmp)
    gen = tmp / "gen"
    subprocess.run([bench.ROOT / "backend/jc.sh", std, gen, tmp / "bench.ml", tmp / "tree.ml"],
                   env=dict(os.environ, OCAMLJC_FLAGS="-jvm-emitter java"), check=True)
    subprocess.run(["javac", "-cp", f"{cp}:{gen}/classes", "-d", gen / "classes", HERE / "Measure.java", HERE / "PersistentMap.java"], check=True)
    source = (gen / "M_Tree.java").read_text()
    versions = ["control", "args", "node", "key"] + (["value"] if kind == "map" else []) + ["compact", "checks"]
    if focus:
        versions = ["control", "key", "compact"]
    for v in versions:
        out = tmp / v
        out.mkdir()
        java = out / "M_Tree.java"
        java.write_text(specialize(source, kind == "map", v))
        subprocess.run(["javac", "-cp", f"{cp}:{gen}/classes", "-d", out, java], check=True)
    if focus and kind == "map":
        versions.append("persistent")
    return versions


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--forks", type=int, default=3)
    parser.add_argument("--iters", type=int, default=12)
    parser.add_argument("--only", choices=["map", "set"])
    parser.add_argument("--focus", action="store_true", help="repeat key and compact, plus persistent Java Map")
    args = parser.parse_args()
    if min(args.iters, args.forks) < 1:
        parser.error("iters and forks must be positive")
    std = bench.standard_library(None)
    cp = f"{bench.core_classpath()}:{std}/classes"
    writer = csv.writer(sys.stdout, lineterminator="\n")
    writer.writerow(["kind", "vm", "fork", "version", "ms", "bytes_per_iter", "class_bytes"]
                    + (["gc_count", "gc_ms"] if args.focus else []))
    for kind in ([args.only] if args.only else ["map", "set"]):
        keys = [(i * 1103515245 + 12345) & 0xffffff for i in range(200000)]
        result = sum(range(len(keys))) if kind == "map" else len(keys)
        expected = f"{len(set(keys))} {result} {sum(keys) & 0xfffffff}\n"
        with tempfile.TemporaryDirectory() as d:
            tmp = Path(d)
            versions = build(tmp, kind, cp, std, args.focus)
            for vm, home in [("graal", os.environ["JAVA_HOME"]),
                             ("hotspot", os.getenv("HOTSPOT_HOME", Path.home()/".local/opt/jdk-25.0.5.1+2"))]:
                for fork in range(args.forks):
                    order = versions[::-1] if fork % 2 else versions
                    for v in order:
                        out = tmp / v
                        cmd = [*bench.CAP, Path(home)/"bin/java", *bench.JAVA_FLAGS[:-1], "-Xmx2g",
                               "-cp", f"{out}:{cp}:{tmp}/gen/classes", "Measure"]
                        if v == "persistent":
                            cmd.append("persistent")
                        label = dict(workload=kind, language=f"{vm}/{v}")
                        r = bench.checked(cmd, env=dict(os.environ, BENCH_ITERS=str(args.iters)),
                                          stage="run", **label)
                        times = bench.timings(r.stderr, args.iters, **label)
                        bench.check_output(r.stdout, expected, **label)
                        allocated = int(re.search(r"bytes (\d+)", r.stderr)[1])
                        size = sum(p.stat().st_size for p in out.glob("M_Tree*.class"))
                        if v == "persistent":
                            size = sum(p.stat().st_size for p in (tmp / "gen/classes").glob("PersistentMap*.class"))
                        row = [kind, vm, fork, v, bench.steady(times),
                               allocated // args.iters, size]
                        if args.focus:
                            row.extend(map(int, re.search(r"gc (\d+) (\d+)", r.stderr).groups()))
                        writer.writerow(row)
                        sys.stdout.flush()


if __name__ == "__main__":
    main()
