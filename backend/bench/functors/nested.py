"""Compare a compiler from before nested functor imports were expanded with the current one.

--base is a build saved from 5dde4ee or earlier by compare.py --save, or its ocamljc.exe. Both
compile against the current standard library and runtime. nested.patch is the original prototype,
since integrated in functor_inline.ml."""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile

from probe import HERE, bench, compile_units, measure, reference

BACKEND = HERE.parents[1]


def run(tmp, old):
    wrappers = [HERE / "wrappers" / f for f in ("ranked.mli", "ranked.ml", "client.ml")]
    for src in wrappers:
        shutil.copy(src, tmp)
    subprocess.run(["ocamlopt", *[f.name for f in wrappers], "-o", "native"], cwd=tmp, check=True)
    native = subprocess.check_output([tmp / "native"], text=True)
    if native != "3 7 5 0 2 true\n":
        raise ValueError(native)
    expected = reference(tmp, (HERE / "shortest.ml").read_text())
    builds = {}
    for name, compiler in [("stock", old), ("nested", BACKEND / "_build/default/ocamljc.exe")]:
        for emitter in ("java", "direct"):
            gen, cp = compile_units(tmp / (name + emitter), wrappers, compiler=compiler, emitter=emitter)
            result = subprocess.check_output(["java", "-Xverify:all", *bench.JAVA_FLAGS, "-cp", cp, "Main"], text=True)
            if result != native:
                raise ValueError((name, emitter, result))
            if emitter == "java":
                code = (gen / "M_Client.java").read_text()
                calls = code.count("M_Ranked.camlRanked$2efunctor_")
                if calls != (3 if name == "stock" else 1):
                    raise ValueError((name, calls))
        gen, builds[name] = compile_units(tmp / name, [HERE.parent / "bench.ml", HERE / "shortest.ml"],
                                          compiler=compiler, emitter="direct")
        methods = subprocess.check_output(["javap", "-cp", builds[name], "M_Shortest"], text=True)
        if ("2esift_up_" in methods) != (name == "nested"):
            raise ValueError(name)
    measure("shortest", builds, 4, 32, expected)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--base", type=Path, required=True)
    base = parser.parse_args().base.resolve()
    with tempfile.TemporaryDirectory() as directory:
        run(Path(directory), base / "ocamljc.exe" if base.is_dir() else base)
