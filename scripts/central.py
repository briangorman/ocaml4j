"""Stage the tested release artifacts, then submit one signed Central Portal bundle."""
import argparse
import base64
import filecmp
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
from xml.etree import ElementTree
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
TARGET = ROOT / "target"
REPO = TARGET / "central"
PLATFORMS = ("linux-x86_64", "linux-aarch64", "macos-aarch64")
API = "https://central.sonatype.com/api/v1/publisher"


def coordinates(tag):
    parent = ElementTree.parse(ROOT / "pom.xml")
    version = parent.findtext("{*}version")
    if not re.fullmatch(r"\d+\.\d+\.\d+(?:-[a-zA-Z0-9]+)*", version) or "SNAPSHOT" in version.upper():
        raise ValueError(f"Invalid release version {version}")
    if tag != "v" + version:
        raise ValueError(f"Expected tag v{version}, got {tag}")
    modules = [".", *(m.text for m in parent.findall("{*}modules/{*}module") if m.text != "tests"), "sdk"]
    entries = {}
    for module in modules:
        pom = ROOT / module / "pom.xml"
        model = ElementTree.parse(pom)
        artifact = model.findtext("{*}artifactId")
        if module != "." and model.findtext("{*}parent/{*}version") != version:
            raise ValueError(f"Parent version mismatch in {pom}")
        if model.findtext("{*}version", version) != version:
            raise ValueError(f"Version mismatch in {pom}")
        prefix = Path("org/ocaml4j") / artifact / version / f"{artifact}-{version}"
        entries[Path(f"{prefix}.pom")] = pom
        if module == ".":
            continue
        for suffix in ("", "-sources", "-javadoc"):
            jar = Path(f"{prefix}{suffix}.jar")
            entries[jar] = TARGET / "modules" / module / "target" / jar.name
        if module == "core":
            for platform in PLATFORMS:
                jar = Path(f"{prefix}-capi-{platform}.jar")
                entries[jar] = TARGET / "bridges" / jar.name
    return entries


def stage(entries):
    for path, source in entries.items():
        if not source.is_file() or not source.stat().st_size:
            raise ValueError(f"Missing artifact {source}")
        if path.suffix == ".jar":
            with ZipFile(source) as jar:
                if "-capi-" in path.name:
                    platform = path.stem.split("-capi-")[1]
                    ext = "dylib" if platform.startswith("macos") else "so"
                    jar.getinfo(f"org/ocaml4j/capi/{platform}/libocaml4j_capi.{ext}")
                if "sdk/SDK_VERSION" in jar.namelist():
                    if jar.read("sdk/SDK_VERSION").decode().strip() != path.parent.name:
                        raise ValueError("SDK version mismatch")
        if path.name == f"ocaml4j-sdk-{path.parent.name}.jar":
            if not filecmp.cmp(source, TARGET / "verified" / path.name, shallow=False):
                raise ValueError("The Maven SDK differs from the tested SDK")
        dest = REPO / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, dest)


def bundle(entries):
    output = TARGET / "central.zip"
    with ZipFile(output, "w", ZIP_DEFLATED) as archive:
        for path in entries:
            source = REPO / path
            archive.write(source, str(path))
            archive.write(str(source) + ".asc", str(path) + ".asc")
            data = source.read_bytes()
            for algorithm in ("md5", "sha1", "sha256", "sha512"):
                digest = hashlib.new(algorithm, data, usedforsecurity=False).hexdigest()
                archive.writestr(f"{path}.{algorithm}", digest)
    return output


def publish(tag, archive):
    user = os.environ["CENTRAL_USERNAME"]
    password = os.environ["CENTRAL_PASSWORD"]
    if not user or not password:
        raise ValueError("Set CENTRAL_USERNAME and CENTRAL_PASSWORD to a Central Portal token pair")
    token = base64.b64encode(f"{user}:{password}".encode()).decode()

    def post(path, *args):
        # Supply the token on stdin so it stays out of the command line and logs.
        return subprocess.run(
            ["curl", "--silent", "--show-error", "--fail-with-body", "--max-time", "300",
             "--request", "POST", "--header", "@-", *args, API + path],
            input=f"Authorization: Bearer {token}\n", text=True, stdout=subprocess.PIPE, check=True
        ).stdout.strip()

    deployment = post(f"/upload?name=ocaml4j-{tag}&publishingType=AUTOMATIC",
                      "--form", f"bundle=@{archive};type=application/octet-stream")
    if not re.fullmatch(r"[0-9a-fA-F-]{36}", deployment):
        raise ValueError("Unexpected deployment ID from Central")
    print(f"Central deployment {deployment}", flush=True)
    for _ in range(180):
        status = json.loads(post(f"/status?id={deployment}", "--retry", "3"))
        state = status["deploymentState"]
        print(state, flush=True)
        if state == "PUBLISHED":
            return
        if state == "FAILED":
            raise ValueError(status.get("errors", "Central rejected this deployment"))
        time.sleep(15)
    raise TimeoutError(f"Check Central deployment {deployment} before retrying")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("check", "stage", "publish"))
    parser.add_argument("tag")
    args = parser.parse_args()
    files = coordinates(args.tag)
    if args.command == "stage":
        stage(files)
    elif args.command == "publish":
        publish(args.tag, bundle(files))
