"""Build and cache the JVM standard library using Linux and macOS file APIs."""

import fcntl
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile


HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
SELFHOST_HEADER = "# ocamljc compiled to Java classes (backend/selfhost.sh); flags as ocamljc.exe's."
SELFHOST_CLASSPATH = re.compile(r'-cp "([^"]+)" Main "\$@"$', re.MULTILINE)
BUILD_OPTIONS = (
    "OCAMLJ_EMITTER", "OCAMLJC_FLAGS", "OCAMLJ_JAVA_OPTS", "JAVA_TOOL_OPTIONS",
    "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS",
)


def executable(name):
    path = shutil.which(name)
    if path is None:
        raise FileNotFoundError(f"executable not found: {name}")
    return Path(os.path.abspath(path))


def classpath_entries(classpath):
    return [Path(entry) for entry in classpath.split(os.pathsep)]


def compiler_classpath(compiler):
    with compiler.open("rb") as stream:
        if stream.read(2) != b"#!":
            return []
    script = compiler.read_text(errors="replace")
    # Reuse builds only if the launcher's dependencies are known. The
    # generated selfhost.sh script puts its entire classpath on one line.
    match = SELFHOST_CLASSPATH.search(script)
    if SELFHOST_HEADER in script.splitlines() and match:
        return classpath_entries(match.group(1))
    return None


def source_files(source):
    yield from (p for p in source.rglob("*") if p.suffix in (".ml", ".mli", ".awk") and p.is_file())


def cache_key(compiler, javac, source, core):
    compiler_cp = compiler_classpath(compiler)
    if compiler_cp is None:
        return None

    digest = hashlib.sha256()
    for option in (*[os.environ.get(name, "") for name in BUILD_OPTIONS], core):
        digest.update(os.fsencode(option) + b"\0")

    files = [compiler, HERE / "jstd.py", HERE / "jstd.sh", HERE / "stdlib.sh", HERE / "prims.sh",
             HERE / "corecp.sh", HERE / "scanf.patch", ROOT / "scripts/capped.sh", *classpath_entries(core)]
    tools = [tool for tool in (javac, executable("java") if compiler_cp else None) if tool]
    for tool in tools:
        files.append(tool)
        release = tool.resolve().parent.parent / "release"
        if release.is_file():
            files.append(release)
    for entry in compiler_cp:
        if entry.is_dir():
            files.extend(p for p in entry.rglob("*") if p.name != ".done" and p.is_file())
        else:
            files.append(entry)
    files.extend(source_files(source))
    for library in ("unix", "str", "systhreads", "runtime_events", "dynlink"):
        files.extend(source_files(source.parent / "otherlibs" / library))

    for path in sorted(set(files)):
        contents = hashlib.sha256()
        with path.open("rb") as stream:
            for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                contents.update(chunk)
        digest.update(os.fsencode(path) + b"\0")
        digest.update(contents.digest())
    return digest.hexdigest()


def script_output(*args):
    return subprocess.check_output(args, text=True).strip()


def complete(path, key):
    marker = path / "classes/.done"
    units = path / "stdlib.units"
    return marker.is_file() and marker.read_text().strip() == key and units.is_file() and units.stat().st_size


def publish_alias(std, generation):
    if std.is_symlink() and std.resolve() == generation:
        return
    with tempfile.TemporaryDirectory(prefix=f"{std.name}.link.", dir=std.parent) as tmp:
        link = Path(tmp) / "current"
        link.symlink_to(os.path.relpath(generation, std.parent.resolve()), target_is_directory=True)
        if not std.is_symlink() and std.is_dir():
            # Migrate a directory created by older versions without discarding it.
            legacy = Path(tempfile.mkdtemp(prefix="legacy-", dir=generation.parent))
            std.rename(legacy / "stdlib")
            try:
                link.replace(std)
            except OSError:
                (legacy / "stdlib").rename(std)
                raise
        else:
            link.replace(std)


def javac_path():
    """javac, if there is one: only the java emitter leaves sources for it."""
    path = shutil.which("javac")
    return Path(os.path.abspath(path)) if path else None


def build(std):
    compiler = executable(os.environ.get("OCAMLJC") or HERE / "_build/default/ocamljc.exe")
    javac = javac_path()
    source = Path(script_output(HERE / "stdlib.sh", "--source-dir"))
    core = script_output(HERE / "corecp.sh")
    key = cache_key(compiler, javac, source, core)
    versions = (std.parent / (std.name + ".generations")).resolve()
    versions.mkdir(exist_ok=True)
    if key is not None:
        generation = versions / key
        if complete(generation, key):
            publish_alias(std, generation)
            return generation

    with tempfile.TemporaryDirectory(prefix="stage-", dir=versions) as stage_dir:
        stage = Path(stage_dir)
        subprocess.run([HERE / "stdlib.sh", stage], check=True, stdout=sys.stderr,
                       env=dict(os.environ, OCAMLJC=str(compiler)))
        classes = stage / "classes"
        classes.mkdir(exist_ok=True)
        sources = sorted(stage.glob("*.java"))
        if sources:
            if javac is None:
                raise FileNotFoundError("executable not found: javac (OCAMLJ_EMITTER=direct does without it)")
            subprocess.run(
                [ROOT / "scripts/capped.sh", "-m", "6G", "-t", "900", javac, "-nowarn",
                 "-d", classes, "-cp", os.pathsep.join((str(classes), core)), *sources],
                check=True, stdout=sys.stderr,
            )
        if key is not None and cache_key(compiler, javac, source, core) != key:
            raise ValueError("standard library inputs changed during the build")
        (classes / ".done").write_text((key or stage.name) + "\n")
        generation = versions / (key or stage.name.replace("stage-", "uncacheable-", 1))
        if generation.exists():
            raise ValueError(f"incomplete standard library generation at {generation}")
        stage.rename(generation)
        publish_alias(std, generation)
        return generation


def main():
    std = Path(os.path.abspath(os.environ.get("JSTD") or HERE / "_build/jstd"))
    if std == std.parent:
        raise ValueError(f"cannot publish a standard library over {std}")
    std.parent.mkdir(parents=True, exist_ok=True)
    with std.with_name(std.name + ".lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        generation = build(std)
    print(generation)


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        sys.exit(f"jstd: {error}")
    except (OSError, ValueError) as error:
        sys.exit(f"jstd: {error}")
