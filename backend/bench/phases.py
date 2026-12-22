"""Measure native ocamljc CPU time by phase on AWFY, using a disposable compiler."""
import argparse
import csv
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

from awfy import run as suite

BACKEND = Path(__file__).resolve().parents[1]


def instrument(work):
    for name in ("dune", "dune-project", "ocamljc.ml", "jvm_java.ml", "vector_opt.ml",
                 "raw_storage.ml", "option_fields.ml", "option_return.ml",
                 "functor_inline.ml", "trec_layout.ml"):
        shutil.copyfile(BACKEND / name, work / name)
    source = work / "ocamljc.ml"
    code = source.read_text()
    # Charge each interval to the phase that just finished. Outside compile_typed
    # this includes the driver, type checking, metadata and launcher generation.
    for marker, phase in [
        ("let compiled () =\n      List.filter_map", "last_unit"),
        ("Option.iter (fun order -> write_main ?map_file", "launcher"),
        ("Compilenv.reset modname;", "frontend_driver"),
        ("if !Clflags.dump_lambda then", "lambda"),
        ("let visible_units =\n        modname", "closure"),
        ("let required = List.map Ident.name (Ident.Set.elements program.required_globals)", "load_path"),
        ("emit_unit ~outdir:!outdir", "metadata"),
        ("match Jvm_java.compile text with", "lower"),
        ("List.iter (fun (name, data) -> write_class dir name data) files", "classgen"),
        ("Compilenv.save_unit_info (output_prefix", "lower_rest"),
    ]:
        if code.count(marker) != 1:
            raise ValueError(f"update instrumentation for {marker}")
        code = code.replace(marker, f'Phase.tick "{phase}"; ' + marker)
    source.write_text(code.replace(" -> write_class dir name data) files",
                                   ' -> write_class dir name data) files; Phase.tick "write"'))
    jvm = work / "jvm_java.ml"
    code = jvm.read_text()
    if code.count("match parse text with") != 1:
        raise ValueError("update instrumentation for Jvm_java.compile")
    jvm.write_text(code.replace("match parse text with",
                                'let parsed = parse text in Phase.tick "parse"; match parsed with'))
    (work / "phase.ml").write_text("""
let last = ref (Sys.time ())
let tick name =
  let t = Sys.time () in
  Printf.eprintf "PHASE %s %.6f\\n" name ((t -. !last) *. 1000.);
  last := t
let () = at_exit (fun () -> tick "driver_end")
""")
    subprocess.run(["dune", "build", "--root", work], check=True, cwd=work)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cmt", action="store_true", help="use prebuilt typed trees and omit -main")
    args = parser.parse_args()
    std = suite.base.standard_library(None)
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        instrument(work)
        dest = work / "out"
        dest.mkdir()
        units = suite.OCAML_UNITS
        order = (std / "stdlib.units").read_text().strip().removesuffix(",Std_exit")
        order += "," + ",".join(u.capitalize() for u in units) + ",Std_exit"
        inputs = [suite.HERE / "ocaml" / (u + ".ml") for u in units]
        if args.cmt:
            for src in inputs:
                shutil.copyfile(src, dest / src.name)
            subprocess.run(["ocamlopt", "-I", "+unix", "-bin-annot", "-c",
                            *(src.name for src in inputs)], cwd=dest, check=True)
            inputs = [dest / (u + ".cmt") for u in units]
        else:
            inputs.extend(["-main", order])
        cmd = [work / "_build/default/ocamljc.exe", "-jvm-emitter", "direct", "-nostdlib", "-nocwd", "-w", "-a",
               "-d", dest, "-I", std, "-prims", BACKEND / "_build/prims.tsv",
               *inputs]
        writer = csv.writer(sys.stdout, lineterminator="\n")
        for i in range(7):
            result = subprocess.run(cmd, capture_output=True, text=True)
            if result.returncode:
                sys.exit(result.stderr)
            totals = {}
            for line in result.stderr.splitlines():
                if line.startswith("PHASE "):
                    _, phase, ms = line.split()
                    totals[phase] = totals.get(phase, 0) + float(ms)
            if i == 0:
                writer.writerow(["run", *totals, "total_ms"])
            writer.writerow([i + 1, *(round(t, 3) for t in totals.values()), round(sum(totals.values()), 3)])


if __name__ == "__main__":
    main()
