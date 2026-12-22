#!/usr/bin/env python3
"""Archive a built native ocamljc SDK for the host platform."""

import argparse
from pathlib import Path
import platform
import re
import tarfile
import tempfile
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parent.parent
POM = ET.parse(ROOT / "pom.xml")
MAVEN_VERSION = POM.findtext("{*}version")


def archive_sdk(output, version, stdlib, ocaml_source):
    if not re.fullmatch(r"[0-9][A-Za-z0-9.-]*", version):
        raise ValueError("invalid SDK version")
    name = f"ocaml4j-sdk-{version}-{platform.system().lower()}-{platform.machine()}"
    basename = f"{name}.tar.gz"
    assets = {}

    def include(source, destination=None):
        source = Path(source)
        destination = source if destination is None else Path(destination)
        absolute = source if source.is_absolute() else ROOT / source
        if not absolute.is_file():
            raise FileNotFoundError(f"missing SDK input: {absolute}")
        assets[destination] = absolute

    for file in ("LICENSE", "NOTICE", "bin/ocamlj", "bin/ocamljc", "scripts/capped.sh",
                 "backend/prims.sh", "backend/_build/default/ocamljc.exe", "ocaml-lib/ocamlc.sh",
                 "ocaml-lib/Makefile"):
        include(file)
    include("core/target/classes/META-INF/ocaml4j/version")
    include("backend/_build/prims.tsv")
    include(ocaml_source / "LICENSE", "licenses/OCaml-5.5.2")
    for module in ("core", "launcher", "tool"):
        include(f"{module}/target/ocaml4j-{module}-{MAVEN_VERSION}.jar")
        if module != "core":
            libraries = sorted((ROOT / f"{module}/target/lib").glob("*.jar"))
            if not libraries:
                raise FileNotFoundError(f"missing SDK's runtime dependencies for {module}")
            for jar in libraries:
                include(jar, jar.relative_to(ROOT))
    for file in ("jvm/jvm.ml", "jvm/jvm.mli", "ppx/ocamlj_ppx.ml",
                 "export/ocamlj_describe.ml"):
        include(Path("ocaml-lib") / file)

    stdlib_destination = Path("backend/_build/jstd")
    include(stdlib / "stdlib.units", stdlib_destination / "stdlib.units")
    include(stdlib / "classes/.done", stdlib_destination / "classes/.done")
    include(stdlib / "classes/M_Stdlib.class", stdlib_destination / "classes/M_Stdlib.class")
    include(stdlib / "M_Stdlib.jdeps", stdlib_destination / "M_Stdlib.jdeps")
    for file in sorted(stdlib.glob("*")):
        if file.suffix in (".cmi", ".cmx", ".jdeps"):
            include(file, stdlib_destination / file.name)
    for file in sorted((stdlib / "classes").rglob("*.class")):
        include(file, stdlib_destination / file.relative_to(stdlib))

    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output) as staging:
        staging = Path(staging)
        marker = staging / "SDK_VERSION"
        marker.write_text(version + "\n", encoding="utf-8")
        assets[Path("SDK_VERSION")] = marker
        archive = staging / basename
        with tarfile.open(archive, "w:gz", dereference=True) as tar:
            for destination, source in sorted(assets.items()):
                tar.add(source, arcname=str(Path(name) / destination), recursive=False)
        archive.replace(output / basename)
    return output / basename


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", default=MAVEN_VERSION, help="version on the SDK archive")
    parser.add_argument("--std", type=Path, default=ROOT / "backend/_build/jstd")
    parser.add_argument("--ocaml-source", type=Path, default=ROOT / "toolchain/target/build/ocaml-5.5.2",
                        help="matching OCaml source tree for its license notice")
    parser.add_argument("--out", type=Path, default=ROOT / "target/release")
    args = parser.parse_args()
    try:
        print(archive_sdk(args.out.resolve(), args.version, args.std.resolve(), args.ocaml_source.resolve()))
    except (OSError, ValueError) as error:
        parser.exit(1, f"package-sdk: {error}\n")


if __name__ == "__main__":
    main()
