#!/usr/bin/env bash
# Linux architecture tests: the host's architecture natively, the other one (x86_64 <-> aarch64)
# under QEMU user-mode emulation.
#
#   tests/qemu/run.sh [all|native|aarch64|x86_64] [maven args...]
#
#   native   - `mvn verify` on the host JDK (every test), then the platform probe
#   aarch64  - on an x86_64 host: a smoke set on a Linux aarch64 GraalVM under qemu-aarch64
#   x86_64   - on an aarch64 host: the same on a Linux x86_64 GraalVM under qemu-x86_64
#   all      - native, then the other architecture (the default)
#
# Emulating the host's own architecture tests nothing the native run does not, so it is refused.
#
# Under emulation everything the JIT generates is translated too (about 30x slower), so Maven
# and javac run natively and only the test JVM (surefire's -Djvm) and the OCaml programs
# (bin/ocamlj, through OCAMLJ_JAVA_HOME) run on the emulated JDK. The C API bridge is
# cross-built for the target next to the host's. The OCaml compiler and ocamlrun stay native:
# bytecode is portable. The default emulated run is a smoke set (the platform probe and the
# differential programs that exercise Platform.java, Unix, threads, domains, signals and
# effects); OCAMLJ_QEMU_FULL=1 runs every test instead (hours).
#
# Requirements on an x86_64 host (Ubuntu/Debian):
#   sudo apt install qemu-user-static gcc-aarch64-linux-gnu libc6-dev-arm64-cross
#   sudo dpkg --add-architecture arm64 && sudo apt update && sudo apt install zlib1g:arm64
# On an aarch64 host the same with gcc-x86-64-linux-gnu, libc6-dev-amd64-cross, zlib1g:amd64.
# The target's GraalVM is downloaded into ~/.cache/ocaml4j/qemu on first use.
#
# Environment:
#   OCAMLJ_QEMU_JAVA_HOME     an existing JDK for the emulated architecture (skips the download)
#   OCAMLJ_QEMU_SYSROOT       the target's sysroot (default /usr/<arch>-linux-gnu)
#   OCAMLJ_QEMU_CROSS_CC      the target's C compiler (default <arch>-linux-gnu-gcc)
#   OCAMLJ_QEMU_FULL=1        run every test under emulation, not the smoke set
#   OCAMLJ_QEMU_PROGRAMS      regex of tests/ocaml programs for the smoke set
#   OCAMLJ_QEMU_MEMORY        cap for each Maven run (default 24G)
#   OCAMLJ_QEMU_TIMEOUT       wall-clock seconds per Maven run (default 3600; 14400 when FULL)
#   OCAMLJ_TEST_TIMEOUT       seconds per test program under emulation (default 1200, native 300)
#   OCAMLJ_MAVEN_OFFLINE=0    allow Maven to use the network (default: -o)
#
# See tests/qemu/README.md.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
source "$root/env.sh"
host_java_home="$JAVA_HOME"

graal_version=25.0.2
cache="${XDG_CACHE_HOME:-$HOME/.cache}/ocaml4j/qemu"
memory="${OCAMLJ_QEMU_MEMORY:-24G}"
full="${OCAMLJ_QEMU_FULL:-0}"
if [[ "$full" == 1 ]]; then limit="${OCAMLJ_QEMU_TIMEOUT:-14400}"; else limit="${OCAMLJ_QEMU_TIMEOUT:-3600}"; fi
# Platform-sensitive programs: Unix (struct layouts, sockets, files, signals), threads, domains,
# marshalling and weak pointers, effects (JDK continuations), exceptions and exit codes.
smoke="${OCAMLJ_QEMU_PROGRAMS:-(basic/(hello|exceptions|exit_code|uncaught)|effects/handlers|stdlib/(unix_lib|threads_lib|domains|marshal_digest_weak))\.ml}"
maven_args=()
[[ "${OCAMLJ_MAVEN_OFFLINE:-1}" == 1 ]] && maven_args+=(-o)

die() { echo "qemu-tests: $*" >&2; exit 2; }

usage() {
  awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; next } NR > 1 { exit }' "${BASH_SOURCE[0]}"
}

[[ "$(uname -s)" == Linux ]] || die "only Linux is supported"
case "$(uname -m)" in
  x86_64) host_arch=x86_64; other_arch=aarch64 ;;
  aarch64|arm64) host_arch=aarch64; other_arch=x86_64 ;;
  *) die "unsupported host architecture $(uname -m)" ;;
esac

capped_mvn() {
  (cd "$root" && OCAMLJ_CDS=0 "$root/scripts/capped.sh" -m "$memory" -t "$limit" mvn "${maven_args[@]}" "$@")
}

# Checks that the JVM is the expected platform and that the C API bridge for it loads from the jar.
platform_probe() {
  local java_home="$1"
  local work
  work="$(mktemp -d "${TMPDIR:-/tmp}/ocamlj-qemu-probe.XXXXXX")"
  "$host_java_home/bin/javac" --release 25 -d "$work" "$root/tests/qemu/PlatformProbe.java"
  OCAMLJ_CDS=0 "$root/scripts/capped.sh" -m 4G -t 600 "$java_home/bin/java" --enable-native-access=ALL-UNNAMED \
    -cp "$work:$root/launcher/target/ocaml4j-launcher-$(<"$root/core/target/classes/META-INF/ocaml4j/version").jar:$root/launcher/target/lib/*" \
    PlatformProbe
  rm -rf "$work"
}

run_native() {
  echo "==> native linux/$host_arch ($host_java_home)"
  capped_mvn verify "$@"
  platform_probe "$host_java_home"
}

# The GraalVM CE build for arch (aarch64 or x86_64), downloaded once.
target_jdk() {
  local arch="$1"
  if [[ -n "${OCAMLJ_QEMU_JAVA_HOME:-}" ]]; then echo "$OCAMLJ_QEMU_JAVA_HOME"; return; fi
  local dist; [[ "$arch" == x86_64 ]] && dist=x64 || dist=aarch64
  local dest="$cache/$arch/graalvm-community-openjdk-${graal_version}+10.1"
  if [[ ! -x "$dest/bin/java" ]]; then
    mkdir -p "$cache/$arch"
    local tarball="$cache/$arch/graalvm-community-jdk-${graal_version}_linux-${dist}.tar.gz"
    if [[ ! -s "$tarball" ]]; then
      echo "qemu-tests: downloading GraalVM CE $graal_version for Linux $arch..." >&2
      curl -fL --retry 3 --progress-bar -o "$tarball.part" \
        "https://github.com/graalvm/graalvm-ce-builds/releases/download/jdk-${graal_version}/graalvm-community-jdk-${graal_version}_linux-${dist}_bin.tar.gz"
      mv "$tarball.part" "$tarball"
    fi
    tar -xzf "$tarball" -C "$cache/$arch"
  fi
  [[ -x "$dest/bin/java" ]] || die "unexpected archive layout: $dest/bin/java is missing"
  echo "$dest"
}

run_emulated() {
  local arch="$1"; shift
  [[ "$arch" != "$host_arch" ]] ||
    die "$arch is this host's architecture: emulating it tests nothing the native run does not (use 'native')"

  local qemu
  qemu="$(command -v "qemu-$arch-static" || command -v "qemu-$arch" || true)"
  [[ -n "$qemu" ]] || die "qemu-$arch-static is not installed (apt install qemu-user-static)"
  [[ -r "/proc/sys/fs/binfmt_misc/qemu-$arch" ]] && grep -q '^enabled' "/proc/sys/fs/binfmt_misc/qemu-$arch" ||
    die "$arch binfmt is not registered or disabled (sudo systemctl restart systemd-binfmt)"

  local sysroot="${OCAMLJ_QEMU_SYSROOT:-/usr/$arch-linux-gnu}"
  local loader; [[ "$arch" == aarch64 ]] && loader=ld-linux-aarch64.so.1 || loader=ld-linux-x86-64.so.2
  [[ -e "$sysroot/lib/$loader" || -e "$sysroot/lib64/$loader" ]] ||
    die "$arch sysroot not found at $sysroot (apt install libc6-dev-$([[ $arch == aarch64 ]] && echo arm64 || echo amd64)-cross)"
  [[ -e "$sysroot/lib/libz.so.1" || -e "/usr/lib/$arch-linux-gnu/libz.so.1" ]] ||
    die "$arch zlib is missing (dpkg --add-architecture; apt install zlib1g:$([[ $arch == aarch64 ]] && echo arm64 || echo amd64))"
  local cc="${OCAMLJ_QEMU_CROSS_CC:-$arch-linux-gnu-gcc}"
  command -v "$cc" >/dev/null || die "$cc is not installed"

  local java_home
  java_home="$(target_jdk "$arch")"
  echo "==> linux/$arch under $qemu ($java_home)"

  # Native build; the target's C API bridge goes next to the host's in core's jar.
  make -s -C "$root/capi" UNAME_M="$arch" CC="$cc" \
    NATIVE_DIR="$root/core/target/classes/org/ocaml4j/capi"
  capped_mvn -q -DskipTests install -pl core,runtime,launcher,tool,maven-plugin

  local tests=() programs=".*"
  if [[ "$full" != 1 ]]; then
    programs="$smoke"
    tests=(-Dtest='DifferentialTest#programsMatchOcamlrun' -Dsurefire.failIfNoSpecifiedTests=false)
  fi
  QEMU_LD_PREFIX="$sysroot" OCAMLJ_JAVA_HOME="$java_home" OCAMLJ_DIFF_PROGRAMS="$programs" \
    OCAMLJ_TEST_TIMEOUT="${OCAMLJ_TEST_TIMEOUT:-1200}" \
    capped_mvn verify -pl tests -Djvm="$java_home/bin/java" "${tests[@]}" "$@"
  QEMU_LD_PREFIX="$sysroot" platform_probe "$java_home"
}

target="${1:-all}"
[[ $# -gt 0 ]] && shift
case "$target" in
  all) run_native "$@"; run_emulated "$other_arch" "$@" ;;
  native) run_native "$@" ;;
  aarch64|x86_64) run_emulated "$target" "$@" ;;
  -h|--help|help) usage ;;
  *) usage; exit 2 ;;
esac
