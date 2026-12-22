"""Hashtbl.Make(Int) vs a separately compiled, source-specialized user functor."""
import argparse
from pathlib import Path
import subprocess
import tempfile

from probe import HERE, compile_units, measure, reference


def make_table(source, variant):
    # Extract only the paths exercised by this workload from the installed
    # OCaml library. Keep the bucket operations and in-place resize identical.
    def part(a, b):
        start = source.index(a)
        return source[start:source.index(b, start)]

    types = part("type ('a, 'b) t =", "let flip_ongoing_traversal")
    if variant in ("key", "both"):
        types = types.replace("mutable key: 'a;", "mutable key: int;")
    if variant == "both":
        types = types.replace("mutable data: 'b;", "mutable data: int;")
    # The abstract version has no type equality at the functor definition.
    constraint = "" if variant == "abstract" else " with type t = int"
    return "".join([
        f"module Make(H : Hashtbl.HashedType{constraint}) = struct\n",
        types,
        """let create n =
  { initial_size = n; size = 0; seed = 0; data = Array.make n Empty }
""",
        part("let length h =", "let iter f h ="),
        part("    let key_index h key =", "    let add h key data =").replace("H.seeded_hash h.seed", "H.hash"),
        part("    let rec remove_bucket", "    let find_and_remove"),
        part("    let remove h key =", "    let rec find_rec_opt"),
        part("    let rec retrieve_bucket", "    let find_and_replace"),
        part("    let replace h key data =", "    (* Iterators *)"),
        "end\n",
    ])


def run(root, args):
    lib = Path(subprocess.check_output(["ocamlopt", "-where"], text=True).strip())
    source = (lib / "hashtbl.ml").read_text()
    workload = (HERE.parent / "programs/hashtbl.ml").read_text()
    client = "module H = Hashtbl.Make (Int)\n" + workload.replace("Hashtbl.", "H.")
    expected = reference(root, client)
    table, work = root / "table.ml", root / "work.ml"
    builds = {}
    versions = (["abstract", "generic", "key", "both"] if args.user_only else
                ["stock", "never", "generic", "key", "both"])
    for variant in versions:
        files = [HERE.parent / "bench.ml"]
        if variant in ("stock", "never"):
            work.write_text(client if variant == "stock" else client.replace("Make (", "Make [@inlined never] ("))
        else:
            table.write_text(make_table(source, variant))
            files.append(table)
            work.write_text(client.replace("Hashtbl.Make", "Table.Make"))
        gen, builds[variant] = compile_units(root / variant, [*files, work])
        java = (gen / "M_Work.java").read_text()
        if ("2eretrieve_bucket_" in java) != (variant != "never"):
            raise ValueError("unexpected expansion in " + variant)
        expected_node = {"abstract": "Block3", "generic": "TRec1_R3_1",
                         "key": "TRec1_R3_1", "both": "TRec1_R3_3"}.get(variant)
        if expected_node and f"new {expected_node}(0, key_2, data_5, l_4)" not in java:
            raise ValueError("unexpected insertion layout in " + variant)
        if args.inspect:
            (args.inspect / (variant + ".java")).write_text(java)
    measure("buckets", builds, args.forks, args.iters, expected)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--forks", type=int, default=5)
    parser.add_argument("--iters", type=int, default=24)
    parser.add_argument("--user-only", action="store_true")
    parser.add_argument("--inspect", type=Path)
    with tempfile.TemporaryDirectory() as tmp:
        run(Path(tmp), parser.parse_args())
