"""Compare Pqueue's two min functors and private Dynarray storage variants."""
import argparse
from pathlib import Path
import re
import tempfile

from probe import HERE, compile_units, measure, recompile, reference

BUFFER = """
private static final class BufferProbe {
    ELEMENT[] a = new ELEMENT[0];
    int n;
    static Object create(long unit) { return new BufferProbe(); }
    static long length(Object x) { return ((BufferProbe)x).n; }
    static Object get(Object x, long i) { return ((BufferProbe)x).a[(int)i]; }
    static long set(Object x, long i, Object v) {
        ((BufferProbe)x).a[(int)i] = CAST v;
        return 0;
    }
    static long add_last(Object x, Object v) {
        BufferProbe b = (BufferProbe)x;
        if (b.n == b.a.length) {
            int cap = b.n <= 512 ? Math.max(8, 2 * b.n) : b.n + b.n / 2;
            b.a = java.util.Arrays.copyOf(b.a, cap);
        }
        b.a[b.n++] = CAST v;
        return 0;
    }
    static Object pop_last(Object x) {
        BufferProbe b = (BufferProbe)x;
        ELEMENT v = b.a[--b.n];
        b.a[b.n] = EMPTY;
        return v;
    }
}
"""


def buffer(src, primitive):
    # Preserve the generated comparison, sift loops, polls and callback ABI.
    # Only the measured queue reaches these accesses and all indices are valid.
    src, n = re.subn(r"M_Stdlib__Dynarray\.camlStdlib__Dynarray\$2e(get|set|add_last|pop_last|create)_\d+(?:\$u)?\(",
                     r"BufferProbe.\1(", src)
    if n < 20 or "BufferProbe.pop_last(" not in src:
        raise ValueError("missing heap operations")
    src = src.replace("TRec1_R3_1.gl0(", "BufferProbe.length(")
    body = BUFFER.replace("ELEMENT", "long" if primitive else "Object")
    body = body.replace("EMPTY", "0L" if primitive else "null").replace("CAST", "(Long)" if primitive else "")
    return src[:src.rindex("}")] + body + "}\n"


def unbox_sifts(java):
    # Keep keys primitive from a successful array read through comparison and
    # movement. No callbacks, tail calls or OCaml exceptions on these reads.
    java = java.replace("    static Object get(Object x, long i)", """
    static long getLong(Object x, long i) { return ((BufferProbe)x).a[(int)i]; }
    static long set(Object x, long i, long v) {
        ((BufferProbe)x).a[(int)i] = v;
        return 0;
    }
    static Object get(Object x, long i)""")
    for method, expected in [("sift_up", 1), ("sift_down", 3)]:
        match = re.search(r"^public static long \w+\$2e" + method + r"_\d+\$u\(.*?^\}\n\n", java, re.S | re.M)
        if not match:
            raise ValueError(method)
        body = match[0]
        pattern = (r"Object (r\d+);\ntry \{\n\1 = \n/\*@\d+\*/BufferProbe\.get\(([^;]+)\);\n"
                   r"\} catch \(TailCall tc\d+\) \{\n\1 = Rt.trampoline\(tc\d+\);\n\}\n"
                   r"if \(\1 instanceof OCamlException\) return Rt.raiseLong\(\1\);\n"
                   r"Object (\w+) = \1;\n\1 = null;")
        reads = re.findall(pattern, body)
        if len(reads) != expected:
            raise ValueError((method, reads))
        body = re.sub(pattern, r"long \3 = BufferProbe.getLong(\2);", body)
        for _, _, var in reads:
            body = body.replace(f"((Long) ((Object) {var})).longValue()", var).replace(f"{var} = null;", "")
        java = java[:match.start()] + body + java[match.end():]
    return java


def run(root, args):
    source = (HERE / "shortest.ml").read_text()
    expected = reference(root, source)
    work = root / "work.ml"
    files = [HERE.parent / "bench.ml", work]
    # Before nested functor imports were expanded MakeMin stayed a call, the control of the
    # recorded results. A compiler saved from then (--base) reproduces it.
    gen, control = compile_units(root / "stock", files, compiler=args.base)
    if ("2esift_up_" in (gen / "M_Work.java").read_text()) != (args.base is None):
        raise ValueError("unexpected expansion of MakeMin in the control")
    work.write_text(source.replace("Pqueue.MakeMin (Int)",
        "Pqueue.MakeMinPoly (struct type 'a t = int let compare = Int.compare end)"))
    gen, poly = compile_units(root / "poly", files)
    java = (gen / "M_Work.java").read_text()
    if "2esift_up_" not in java:
        raise ValueError("MakeMinPoly did not expand")
    builds = {"stock": control, "poly": poly}
    for v in ("objects", "longs"):
        builds[v] = recompile(gen, poly, v, "M_Work.java", buffer(java, v == "longs"))
    if args.sifts:
        java = unbox_sifts(buffer(java, True))
        builds = {"stock": control, "longs": builds["longs"],
                  "sifts": recompile(gen, poly, "sifts", "M_Work.java", java)}
    measure("shortest", builds, args.forks, args.iters, expected)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--sifts", action="store_true")
    parser.add_argument("--base", type=Path, help="ocamljc.exe from 5dde4ee or earlier, for the control")
    parser.add_argument("--forks", type=int, default=4)
    parser.add_argument("--iters", type=int, default=32)
    with tempfile.TemporaryDirectory() as tmp:
        run(Path(tmp), parser.parse_args())
