# Architecture tests under QEMU

`tests/qemu/run.sh` tests Linux on both supported CPU architectures from one machine: the
host's architecture natively, the other one (x86_64 ↔ aarch64) under QEMU user-mode emulation.
It is the local equivalent of the CI matrix's `ubuntu-latest` and `ubuntu-24.04-arm` jobs.

| Target | How it runs |
|---|---|
| `native` | `mvn verify` (every test) on the host JDK, then the platform probe |
| `aarch64` | on an x86_64 host: a smoke set on a Linux aarch64 GraalVM under `qemu-aarch64` (about 4 minutes) |
| `x86_64` | on an aarch64 host: the same on a Linux x86_64 GraalVM under `qemu-x86_64` |
| `all` (default) | `native`, then the other architecture |

```sh
tests/qemu/run.sh                 # native + the other architecture
tests/qemu/run.sh aarch64         # just the emulated smoke set (on an x86_64 host)
OCAMLJ_QEMU_FULL=1 tests/qemu/run.sh aarch64   # every test under emulation (hours)
```

Emulating the host's own architecture tests nothing the native run does not, so the script
refuses it (`x86_64` on an x86_64 host).

## How it works

Under emulation QEMU translates every instruction, including the machine code Graal's JIT
generates, so programs run about 30 times slower than natively. To keep that to the part that
matters:

- **Maven and javac run natively.** Only surefire's forked test JVM (`-Djvm=`) and the OCaml
  programs run on the emulated JDK; `bin/ocamlj` takes it from `OCAMLJ_JAVA_HOME`, which
  overrides `JAVA_HOME` for the program only.
- **The OCaml compiler and `ocamlrun` stay native.** Bytecode is architecture-independent,
  so the differential tests compare the emulated ocamlj against the native `ocamlrun`.
- **The C API bridge is cross-built** (`make -C capi UNAME_M=<arch> CC=<arch>-linux-gnu-gcc`)
  into core's classes next to the host's, so the jar carries both.
- **The smoke set** is the differential programs that exercise what differs between
  architectures: `Platform.java`'s struct layouts and constants through Unix (files, sockets,
  signals), threads and domains, marshalling and weak pointers, effects (JDK continuations),
  exceptions and exit codes. `OCAMLJ_QEMU_PROGRAMS` (a regex on `tests/ocaml` paths) changes it;
  `OCAMLJ_QEMU_FULL=1` runs every test instead.
- **`PlatformProbe.java`** then runs on the target JVM. It fails if the JVM reports the wrong
  architecture, and it loads the C API bridge from the built jar, which catches a bridge built
  for the host instead of the target.

QEMU user mode is not a virtual machine: the kernel and `/proc` are the host's, and the JVM and
its native helpers are target ELF binaries. That covers ABI, struct layouts, FFM and signal
numbers, but not performance, kernel-specific behaviour or hardware features.

## Host requirements (Ubuntu/Debian)

On an x86_64 host:

```sh
sudo apt install qemu-user-static gcc-aarch64-linux-gnu libc6-dev-arm64-cross
sudo dpkg --add-architecture arm64 && sudo apt update && sudo apt install zlib1g:arm64
```

On an aarch64 host, the same with `gcc-x86-64-linux-gnu`, `libc6-dev-amd64-cross` and
`zlib1g:amd64`. Adding the arm64 architecture to apt on amd64 Ubuntu needs the
`ports.ubuntu.com` repository. The script checks each requirement and says what is missing.

The target's GraalVM CE 25.0.2 is downloaded on first use into `~/.cache/ocaml4j/qemu/<arch>/`
(`OCAMLJ_QEMU_JAVA_HOME` uses an existing one). `qemu-user-static` registers the binfmt handler;
if it is missing, `sudo systemctl restart systemd-binfmt`.

## Limits

- **32-bit x86 is not a target.** JEP 503 removed the port in JDK 25, so no 32-bit JDK 25 exists.
- **macOS is not tested here**; it is in the CI matrix.
- **Timing is meaningless under emulation.** The tests assert output and exit status;
  benchmarks stay native. Per-program timeouts are raised to 1200 s (`OCAMLJ_TEST_TIMEOUT`).
