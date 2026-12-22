"""Measure the same user-defined functor in two unmodified AWFY workloads."""
import argparse
from pathlib import Path
import re
import tempfile

from probe import HERE, compile_units, measure, recompile
from awfy.run import OCAML_UNITS


def disable(name, src):
    if name in ("havlak.ml", "deltablue.ml"):
        return src.replace("Dictionary.Identity (", "Dictionary.Identity [@inlined never] (")
    return src


def specialize(src, integer):
    # Only these applications use R4_1 in the two measured units.
    src, n = re.subn(r"TRec1_R4_1\b", "ProbeEntry", src)
    if n not in (33, 40):
        raise ValueError(f"unexpected dictionary access count {n}")
    entry = """
private static final class ProbeEntry {
    final long hash;
    final Object key;
    Object next;
    VALUE value;
    ProbeEntry(int tag, long hash, Object key, Object v, Object next) {
        this.hash = hash;
        this.key = key;
        this.value = CAST v;
        this.next = next;
    }
    static long gl0(Object x) { return ((ProbeEntry)x).hash; }
    static Object ga1(Object x) { return ((ProbeEntry)x).key; }
    static Object ga2(Object x) { return ((ProbeEntry)x).value; }
    static Object go3(Object x) { return ((ProbeEntry)x).next; }
    static void so2(Object x, Object v) { ((ProbeEntry)x).value = CAST v; }
    static void so3(Object x, Object v) { ((ProbeEntry)x).next = v; }
}
"""
    entry = entry.replace("VALUE", "long" if integer else "Object").replace("CAST", "(Long)" if integer else "")
    return src[:src.rindex("}")] + entry + "}\n"


def run(root, args):
    files = [HERE.parent / "awfy/ocaml" / (unit + ".ml") for unit in OCAML_UNITS]
    gen, cp = compile_units(root / "normal", files)
    off, off_cp = compile_units(root / "never", files, disable)
    file = "M_" + args.name.capitalize() + ".java"
    src = (gen / file).read_text()
    if "2einsert_bucket_entry_" not in src or "2einsert_bucket_entry_" in (off / file).read_text():
        raise ValueError("unexpected expansion")
    versions = {"never": off_cp, "control": cp}
    for version in ["plain", "entry"] + (["integer"] if args.name == "Havlak" else []):
        if version == "plain":
            probe, n = re.subn(r"TRec1_R4_1\.ga([12])", r"TRec1_R4_1.go\1", src)
            if n != 8:
                raise ValueError(n)
        else:
            probe = specialize(src, version == "integer")
        versions[version] = recompile(gen, cp, version, file, probe)
    measure(args.name, versions, args.forks, args.iters)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("name", choices=["Havlak", "DeltaBlue"])
    parser.add_argument("--forks", type=int, default=3)
    parser.add_argument("--iters", type=int, default=100)
    with tempfile.TemporaryDirectory() as tmp:
        run(Path(tmp), parser.parse_args())
