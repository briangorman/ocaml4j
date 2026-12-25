#!/usr/bin/env python3
"""Package the self-hosted JVM SDK as an executable JAR or a command-line archive."""

import argparse
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import zipfile
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parent.parent
POM = ET.parse(ROOT / "pom.xml")
MAVEN_VERSION = POM.findtext("{*}version")


def prepare_toolchain(directory, supplied, without_dune):
    """Stage the bytecode compiler suite, Dune and prebuilt interop tools."""
    cap = ROOT / "scripts/capped.sh"

    def run(*args):
        subprocess.run([cap, "-m", "4G", "-t", "300", *args], cwd=directory,
                       check=True, stdout=sys.stderr)

    if subprocess.check_output([cap, "ocamlc", "-version"], text=True).strip() != "5.5.2":
        raise ValueError("SDK packaging requires OCaml 5.5.2")
    if supplied:
        prefix = supplied.resolve()
        if not (prefix / "libexec/dune.bc").is_file():
            raise FileNotFoundError(f"missing bytecode Dune in {prefix}")
    else:
        prefix = directory / "toolchain"
        tools = prefix / "libexec"
        tools.mkdir(parents=True)
        (prefix / "bin").mkdir()
        compiler = shutil.which("ocamlc")
        dune = None if without_dune else shutil.which("dune")
        if not compiler or (not without_dune and not dune):
            raise FileNotFoundError("put OCaml 5.5.2 and Dune on PATH or supply --toolchain")
        bindir = Path(compiler).parent
        for name in ("ocamlc", "ocamldep", "ocamllex", "ocamlobjinfo", "ocaml"):
            source = name if name == "ocaml" else name + ".byte"
            shutil.copy2(bindir / source, tools / (name + ".byte"))
        if dune:
            shutil.copy2(dune, tools / "dune")
            shutil.copy2(Path(dune).parent.parent / "doc/dune/LICENSE.md", prefix / "DUNE-LICENSE.md")
        std = Path(subprocess.check_output([cap, compiler, "-where"], text=True).strip())
        if without_dune:
            for file in std.rglob("*"):
                if file.suffix in (".cma", ".cmi", ".cmo") or file.name == "META":
                    dest = prefix / "lib/ocaml" / file.relative_to(std)
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copy2(file, dest)
            # OCaml 5.5 reads this even for shebang output. Omit the native launcher stub.
            (prefix / "lib/ocaml/runtime-launch-info").write_bytes(b"\0\0")
        else:
            shutil.copytree(std, prefix / "lib/ocaml",
                            ignore=shutil.ignore_patterns("*.o", "*.a", "*.cmx", "*.cmxa", "*.cmxs",
                                                          "*.cmt", "*.cmti", "*.ml", "*.mli", "*.h"))
        run(ROOT / "scripts/toolchain-wrappers.sh", prefix)

    if not without_dune and not (prefix / "bin/dune").is_file():
        raise FileNotFoundError("missing toolchain launcher: bin/dune")
    for name in ("bin/ocamlc", "bin/ocamlrun", "bin/ocamldep", "bin/ocamllex",
                 "libexec/ocamlc.byte", "libexec/ocaml.byte", "lib/ocaml/stdlib.cma",
                 "lib/ocaml/compiler-libs/ocamlcommon.cma"):
        if not (prefix / name).is_file():
            raise FileNotFoundError(f"missing toolchain file: {prefix / name}")
    # A release builder always has the matching host compiler. No make or writes
    # into the installed SDK are needed on the user's machine.
    for name in ("jvm/jvm.mli", "jvm/jvm.ml", "ppx/ocamlj_ppx.ml"):
        shutil.copy2(ROOT / "ocaml-lib" / name, directory)
    run("ocamlc", "-g", "-c", "jvm.mli", "jvm.ml")
    run("ocamlc", "-a", "-o", "jvm.cma", "jvm.cmo")
    run("ocamlc", "-I", "+compiler-libs", "ocamlcommon.cma", "ocamlj_ppx.ml", "-o", "ocamlj_ppx.bc")
    return prefix


def archive_sdk(output, version, stdlib, ocaml_source, toolchain=None, without_dune=True, archive=False, payload=None):
    if not re.fullmatch(r"[0-9][A-Za-z0-9.-]*", version):
        raise ValueError("invalid SDK version")
    name = f"ocaml4j-sdk-{version}"
    if not without_dune:
        name += f"-{platform.system().lower()}-{platform.machine()}"
        archive = True
    basename = name + (".tar.gz" if archive else ".jar")
    assets = {}

    def include(source, destination=None):
        source = Path(source)
        destination = source if destination is None else Path(destination)
        absolute = source if source.is_absolute() else ROOT / source
        if not absolute.is_file():
            raise FileNotFoundError(f"missing SDK input: {absolute}")
        assets[destination] = absolute

    for file in ("LICENSE", "NOTICE"):
        include(file)
    if archive:
        for file in ("bin/ocamlj", "bin/ocamljc", "scripts/capped.sh", "ocaml-lib/ocamlc.sh"):
            include(file)
        include("scripts/sdk-ocamljc.sh", "backend/_build/selfhost/jvm3/ocamljc")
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
                bridge = jar.name.startswith(f"ocaml4j-core-{MAVEN_VERSION}-capi-")
                if not jar.name.startswith("ocaml") or (bridge and not without_dune):
                    include(jar, jar.relative_to(ROOT))
            for dep in (["core", "runtime"] if module == "launcher" else ["core"]):
                include(f"{module}/target/lib/ocaml4j-{dep}-{MAVEN_VERSION}.jar")
    for file in ("jvm/jvm.ml", "jvm/jvm.mli", "ppx/ocamlj_ppx.ml",
                 "export/ocamlj_describe.ml"):
        include(Path("ocaml-lib") / file)

    stdlib_destination = Path("backend/_build/selfhost/jstd")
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
        prefix = prepare_toolchain(staging, toolchain, without_dune)
        for file in sorted(prefix.rglob("*")):
            if file.is_file() and (archive or file.relative_to(prefix).parts[0] != "bin"):
                include(file, Path("toolchain") / file.relative_to(prefix))
        for binding in ("jvm.cma", "jvm.cmi", "ocamlj_ppx.bc"):
            include(staging / binding, Path("ocaml-lib/_build") / binding)
        marker = staging / "SDK_VERSION"
        marker.write_text(version + "\n", encoding="utf-8")
        assets[Path("SDK_VERSION")] = marker
        classes = ROOT / "backend/_build/selfhost/jvm3/classes"
        if not (classes / "Main.class").is_file():
            raise FileNotFoundError("run backend/selfhost.sh --release first")
        compiler = staging / "ocamljc.jar"
        subprocess.run(["jar", "cf", compiler, "-C", classes, "."], check=True)
        include(compiler, "backend/_build/selfhost/ocamljc.jar")
        if without_dune:
            # Keep the bridge out of every copy of core, including the two runtime classpaths.
            core = staging / "core.jar"
            with zipfile.ZipFile(ROOT / f"core/target/ocaml4j-core-{MAVEN_VERSION}.jar") as src, zipfile.ZipFile(core, "w") as dst:
                for entry in src.infolist():
                    if not re.match(r"org/ocaml4j/capi/[^/]+/", entry.filename):
                        dst.writestr(entry, src.read(entry))
            for key in assets:
                if key.name == f"ocaml4j-core-{MAVEN_VERSION}.jar":
                    assets[key] = core
            # Only the Java zstd codec is used. Leave out optional native codecs.
            for key in assets:
                if key.name.startswith("aircompressor-"):
                    dest = staging / key.name
                    if not dest.exists():
                        with zipfile.ZipFile(assets[key]) as src, zipfile.ZipFile(dest, "w") as dst:
                            for entry in src.infolist():
                                if not entry.filename.endswith((".so", ".dylib", ".dll")):
                                    dst.writestr(entry, src.read(entry))
                    assets[key] = dest
        result = staging / basename
        if archive:
            with tarfile.open(result, "w:gz", dereference=True) as tar:
                for destination, source in sorted(assets.items()):
                    tar.add(source, arcname=str(Path(name) / destination), recursive=False)
        else:
            prims = staging / "primitives.txt"
            with prims.open("w") as out:
                # Keep class sharing diagnostics and the release builder's classpath out of the table.
                subprocess.run([ROOT / "bin/ocamlj", "-p"], check=True, stdout=out,
                               env={**os.environ, "OCAMLJ_CDS": "0", "OCAMLJ_CLASSPATH": ""})
            include(prims, "toolchain/primitives.txt")
            contents = staging / "contents"
            for destination, source in assets.items():
                dest = contents / "sdk" / destination
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source, dest)
            if payload:
                payload.mkdir(parents=True, exist_ok=True)
                shutil.copytree(contents / "sdk", payload / "sdk", dirs_exist_ok=True)
                return payload
            subprocess.run(["javac", "-d", contents, ROOT / "sdk/src/main/java/org/ocaml4j/sdk/Sdk.java"], check=True)
            subprocess.run(["jar", "cfe", result, "org.ocaml4j.sdk.Sdk", "-C", contents, "."], check=True)
        result.replace(output / basename)
    return output / basename


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", default=MAVEN_VERSION, help="version on the SDK archive")
    parser.add_argument("--std", type=Path, default=ROOT / "backend/_build/selfhost/jstd")
    parser.add_argument("--ocaml-source", type=Path, default=ROOT / "toolchain/target/build/ocaml-5.5.2",
                        help="matching OCaml source tree for its license notice")
    parser.add_argument("--archive", action="store_true", help="tar.gz with shell launchers")
    parser.add_argument("--payload", type=Path, help="stage SDK resources for the Maven SDK module")
    tools = parser.add_mutually_exclusive_group()
    tools.add_argument("--without-dune", action="store_true", help=argparse.SUPPRESS)
    tools.add_argument("--with-dune", action="store_true", help="host archive with Dune and the native bridge")
    tools.add_argument("--toolchain", type=Path, help="output of scripts/build-jvm-toolchain.sh")
    parser.add_argument("--out", type=Path, default=ROOT / "target/release")
    args = parser.parse_args()
    if args.payload and (args.archive or args.toolchain or args.with_dune):
        parser.error("--payload requires the portable SDK")
    try:
        print(archive_sdk(args.out.resolve(), args.version, args.std.resolve(), args.ocaml_source.resolve(),
                          args.toolchain, not (args.with_dune or args.toolchain), args.archive, args.payload))
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"package-sdk: {error}\n")


if __name__ == "__main__":
    main()
