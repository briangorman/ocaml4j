#!/usr/bin/env bash
# Bootstraps the OCaml toolchain on the JVM from the OCaml source distribution:
# the distribution's own bootstrap compiler (boot/ocamlc, bytecode) runs on ocaml4j and builds
# the standard library, the compiler, the tools, the toplevel, the libraries and ocamldoc from
# source; the result is installed with an ocamlrun that runs bytecode on ocaml4j.
#
#   toolchain/bootstrap/bootstrap.sh [--prefix DIR] [--source TARBALL] [-j N] [--fixpoint]
#
# --prefix   install directory (default toolchain/target/ocaml-VERSION)
# --source   the source tarball (default: the opam download cache, else downloaded from GitHub)
# -j         parallel jobs (default: a third of the CPUs, at most 10; each job is a JVM)
# --fixpoint also rebuild the compiler with itself twice and compare (upstream `make bootstrap`;
#            about three times as long)
#
# Needs a JDK (ocaml4j built: ./dev.sh build), make and sh. No C compiler and no native OCaml:
# configure's output is taken from toolchain/bootstrap/ocaml-VERSION/config (capture-config.sh
# writes it), and ocamlyacc, the one C program the build needs, runs as WebAssembly
# (ocaml-VERSION/ocamlyacc.wasm, compiled from the distribution's yacc/ sources) on the JVM.
# Every tool invocation runs capped (scripts/capped.sh; BOOTSTRAP_JOB_MEMORY, default 3G).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$(cd "$here/../.." && pwd)"
version=5.5.2
sha256=bb3ffef5e4fce4f04915b9f254f570663311e1f227fd669aa87a5ef7de9a1523
url="https://github.com/ocaml/ocaml/releases/download/$version/ocaml-$version.tar.gz"
prefix="$root/toolchain/target/ocaml-$version"
source_tgz=""
jobs=$(( $(nproc 2>/dev/null || sysctl -n hw.ncpu 2>/dev/null || echo 4) / 3 )); (( jobs < 1 )) && jobs=1; (( jobs > 10 )) && jobs=10
fixpoint=false
while [[ $# -gt 0 ]]; do
  case "$1" in
    --prefix) prefix="$2"; shift 2 ;;
    --source) source_tgz="$2"; shift 2 ;;
    -j) jobs="$2"; shift 2 ;;
    --fixpoint) fixpoint=true; shift ;;
    *) echo "usage: bootstrap.sh [--prefix DIR] [--source TARBALL] [-j N] [--fixpoint]" >&2; exit 2 ;;
  esac
done
mkdir -p "$prefix"; prefix="$(cd "$prefix" && pwd)"
data="$here/ocaml-$version"
# configure's output for this platform (capture-config.sh): config-PLATFORM, else Linux x86_64's
config="$data/config-$("$here/platform.sh")"
[[ -d "$config" ]] || config="$data/config"
build="$root/toolchain/target/build/ocaml-$version"
log="$root/toolchain/target/build/bootstrap.log"
[[ -x "$root/bin/ocamlj" && -f "$root/launcher/target/ocaml4j-launcher-$(<"$root/core/target/classes/META-INF/ocaml4j/version").jar" ]] \
  || { echo "bootstrap: build ocaml4j first (./dev.sh build)" >&2; exit 3; }
step() { echo "== $*"; echo "== $*" >> "$log"; }
t0=$(date +%s)

# 1. The source distribution, checked against the release's sha256
if [[ -z "$source_tgz" ]]; then
  cached="$HOME/.opam/download-cache/sha256/${sha256:0:2}/$sha256"
  if [[ -f "$cached" ]]; then source_tgz="$cached"
  else
    source_tgz="$root/toolchain/target/ocaml-$version.tar.gz"
    [[ -f "$source_tgz" ]] || { mkdir -p "$(dirname "$source_tgz")"; curl -fsSL -o "$source_tgz" "$url"; }
  fi
fi
if command -v sha256sum >/dev/null; then actual=$(sha256sum "$source_tgz"); else actual=$(shasum -a 256 "$source_tgz"); fi
[[ "${actual%% *}" == "$sha256" ]] || { echo "bootstrap: checksum mismatch: $source_tgz" >&2; exit 1; }
rm -rf "$build"; mkdir -p "$build"
: > "$log"
tar xzf "$source_tgz" -C "$(dirname "$build")"
cd "$build"

# 2. Configuration without configure: the captured files, for this prefix
while read -r f; do
  sed -e "s|/@OCAMLJ_PREFIX@|$prefix|g" -e "s|/@OCAMLJ_BUILD@|$build|g" "$config/$f" > "$f"
done < "$here/config-files.txt"
# the files configure links (AC_CONFIG_LINKS)
cp otherlibs/unix/unix_unix.ml otherlibs/unix/unix.ml
cp file_formats/cmo_format.mli otherlibs/dynlink/dynlink_cmo_format.mli
cp file_formats/cmxs_format.mli otherlibs/dynlink/dynlink_cmxs_format.mli
cp otherlibs/dynlink/dynlink_platform_intf.ml otherlibs/dynlink/dynlink_platform_intf.mli
# stdlib/runtime-launch-info (OCaml 5.4+) is the runtime ID that ocamlc names in executables'
# launchers, then the native stub of `-launch-method exe`, which a C compiler builds
# (tmpheader.exe). The runtime is a JVM and executables start with a sh launcher
# (LAUNCH_METHOD = sh), so the rule is replaced by one writing the ID alone.
grep -q '^SUFFIXING = true' Makefile.build_config \
  || { echo "bootstrap: the captured configuration does not suffix runtime names" >&2; exit 1; }
# (awk, not sed -i: GNU and BSD sed differ in -i and in the c command)
awk '/^runtime-launch-info: tmpheader.exe$/ { skip = 1; print "runtime-launch-info:"
       print "\t@printf '"'"'$(ZINC_RUNTIME_ID)'"'"' > $@"; next }
     skip { if ($0 ~ /} > \$@$/) skip = 0; next }
     { print }' stdlib/Makefile > stdlib/Makefile.ocamlj && mv stdlib/Makefile.ocamlj stdlib/Makefile
grep -q '^runtime-launch-info:$' stdlib/Makefile \
  || { echo "bootstrap: stdlib/Makefile has no runtime-launch-info rule to replace" >&2; exit 1; }
printf '#!/bin/sh\n# configured for ocaml4j by toolchain/bootstrap (configure was not run)\nexit 0\n' > config.status
chmod +x config.status; touch -t 200001010000 config.status    # older than Makefile.config

# 3. The build's ocamlrun and ocamlyacc run on the JVM. One JIT compiler thread per process: the
#    build runs many short JVMs, where background compilation costs more CPU than it saves.
#    -Docamlj.zstd=false: the runtime reports no zstd, as configured (--without-zstd), so the
#    compiler writes uncompressed .cmi/.cmo files, like an upstream build with this configuration.
cat > boot/ocamlrun <<EOF
#!/bin/sh
# ocamlrun for the bootstrap build: bytecode runs on ocaml4j, capped
OCAMLJ_JAVA_OPTS="-Docamlj.zstd=false \${OCAMLJ_JAVA_OPTS:-}" OCAMLJ_HEAP=\${OCAMLJ_HEAP:-1g} \\
  exec "$root/scripts/capped.sh" -m "\${BOOTSTRAP_JOB_MEMORY:-3G}" -t 1800 "$root/bin/ocamlj" "\$@"
EOF
chmod +x boot/ocamlrun; cp boot/ocamlrun runtime/ocamlrun
cp "$data/ocamlyacc.wasm" yacc/
cat > yacc/ocamlyacc <<EOF
#!/bin/sh
# ocamlyacc for the bootstrap build: the distribution's yacc/ compiled to WASI, run on the JVM
exec "$root/scripts/capped.sh" -m 2G -t 600 "$root/bin/ocamlj" --wasi "$build/yacc/ocamlyacc.wasm" "\$@"
EOF
chmod +x yacc/ocamlyacc

# make -o: the C runtime and ocamlyacc's C build are never made (ocaml4j is the runtime)
no_c=(-o runtime -o boot/ocamlrun -o runtime/ocamlrun -o runtime/libcamlrun.a -o ocamlyacc -o yacc/ocamlyacc)
no_c_stubs=()
for c in camlstr unix threads camlruntime_events; do no_c_stubs+=(-o "lib${c}byt.a" -o "lib${c}nat.a"); done
no_c_stubs+=(-o libthreads.a -o libthreadsnat.a)
mk() { make -j"$jobs" "${no_c[@]}" "$@" >> "$log" 2>&1 || { tail -20 "$log"; echo "bootstrap: make $* failed (log: $log)" >&2; exit 1; }; }

# the compiler and everything built with it (upstream `make world`, minus the C parts)
build_all() {
  step "compiler (ocamlc)"; mk ocamlc
  step "ocamllex, tools"; mk lex-all; mk tools-all
  step "standard library"; mk library
  step "toplevel (ocaml)"; mk ocaml
  step "library dynlink"; mk dynlink-all
  for l in runtime_events unix str systhreads; do
    step "library $l"
    make -C "otherlibs/$l" "${no_c_stubs[@]}" all >> "$log" 2>&1 || { tail -20 "$log"; exit 1; }
  done
  step "ocamldoc"; mk ocamldoc
  step "other tools"; mk othertools
}

step "standard library with boot/ocamlc (coldstart)"
mk runtime/primitives
mk coldstart
build_all

if $fixpoint; then
  # upstream coreboot: the new compiler becomes boot/ocamlc, rebuilds itself twice, and the last
  # two compilers must be identical
  step "fixpoint: the new compiler rebuilds itself"
  mk promote-cross; mk partialclean; mk ocamlc ocamllex tools; mk library
  mk promote; mk partialclean; mk ocamlc; mk lex-all; mk tools-all; mk library
  step "fixpoint: compare"
  mk compare
  rm -f utils/config.ml lex/ocamllex
  build_all
fi

# 4. Install (upstream make install, without the C runtime's libraries). The libraries' stub
# libraries are installed: ocamlc opens them when it links a program that uses the library, to
# check its primitives.
step "install into $prefix"
make "${no_c[@]}" install runtime_BYTECODE_STATIC_LIBRARIES= runtime_BYTECODE_SHARED_LIBRARIES= \
  >> "$log" 2>&1 || { tail -20 "$log"; echo "bootstrap: install failed" >&2; exit 1; }

# The installed runtime: ocamlrun runs bytecode on ocaml4j (bytecode executables start with
# #!$prefix/bin/ocamlrun); ocamlyacc runs its WebAssembly build.
"$here/install-launchers.sh" "$prefix"
echo "bootstrap: OCaml $version for the JVM in $prefix ($(( ($(date +%s) - t0) / 60 )) min)"
