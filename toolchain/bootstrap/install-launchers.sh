#!/usr/bin/env bash
# Installs the launchers of a bootstrapped toolchain (bootstrap.sh) into PREFIX/bin:
#   ocamlrun   runs bytecode on ocaml4j, also under the names OCaml 5.4+ executables look
#              for (ocamlrun-ID and TARGET-ocamlrun-ID: their sh launcher finds the runtime
#              next to the compiler), so ocamlc, ocaml, ocamldep, ... and the programs they
#              build run on the JVM
#   ocamlyacc  the distribution's ocamlyacc as WebAssembly (PREFIX/libexec/ocamlyacc.wasm)
# Both find ocaml4j through OCAMLJ (default: this checkout's bin/ocamlj).
#
#   toolchain/bootstrap/install-launchers.sh PREFIX
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$(cd "$here/../.." && pwd)"
prefix="$(cd "$1" && pwd)"
config="$(ls -d "$here"/ocaml-*/config-"$("$here/platform.sh")" 2>/dev/null | head -1)"
[[ -n "$config" ]] || config="$(ls -d "$here"/ocaml-*/config | head -1)"
version="$(sed -n 's/^#define OCAML_VERSION_STRING "\(.*\)"/\1/p' "$config/runtime/caml/version.h" | head -1)"
runtime_id="$(sed -n 's/^BYTECODE_RUNTIME_ID=//p' "$config/Makefile.config")"
target="$(sed -n 's/^TARGET=//p' "$config/Makefile.config")"
mkdir -p "$prefix/bin" "$prefix/libexec"
# make install leaves the C runtime's names, some of them symbolic links: replaced, not written through
rm -f "$prefix/bin/ocamlrun" "$prefix/bin/ocamlrun-$runtime_id" "$prefix/bin/$target-ocamlrun-$runtime_id"

# The runtime is a sh script. Bytecode executables name it in their #! line, and macOS does not
# run a script as a #! interpreter (Linux does): there bin/ocamlrun is a small native program
# that runs the script, libexec/ocamlrun.sh.
script="$prefix/bin/ocamlrun"
[[ "$(uname -s)" != Darwin ]] || script="$prefix/libexec/ocamlrun.sh"
cat > "$script" <<EOF
#!/bin/sh
# ocamlrun for OCaml $version on the JVM: runs bytecode with ocaml4j (ocamlj).
#   ocamlrun [-b] [-I dir] [-v] program [args...]  |  -p  |  -version  |  -vnum
# OCAMLJ selects the ocamlj command; OCAMLJ_HEAP and OCAMLJ_JAVA_OPTS tune the JVM (see bin/ocamlj).
# The runtime reports no zstd, as this OCaml was configured (--without-zstd).
ocamlj="\${OCAMLJ:-$root/bin/ocamlj}"
export OCAMLJ_JAVA_OPTS="-Docamlj.zstd=false \${OCAMLJ_JAVA_OPTS:-}"
while [ \$# -gt 0 ]; do
  case "\$1" in
    -p) exec "\$ocamlj" -p ;;
    -version) echo "The OCaml runtime, version $version (ocaml4j)"; exit 0 ;;
    -vnum) echo "$version"; exit 0 ;;
    -b|-v|-events) shift ;;              # backtraces are on with OCAMLRUNPARAM=b as usual
    -I) shift 2 ;;                       # ocaml4j implements the stub libraries it loads
    --) shift; break ;;
    *) break ;;
  esac
done
exec "\$ocamlj" "\$@"
EOF
chmod +x "$script"
if [[ "$script" != "$prefix/bin/ocamlrun" ]]; then
  src="$(mktemp -d "${TMPDIR:-/tmp}/ocamlrun-launcher.XXXXXX")"
  cat > "$src/ocamlrun.c" <<'EOF'
/* ocamlrun: runs OCAMLRUN_SCRIPT (the sh runtime launcher) with this program's arguments. */
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
int main(int argc, char **argv) {
  char **args = malloc((argc + 2) * sizeof *args);
  if (args == NULL) return 127;
  args[0] = "/bin/sh";
  args[1] = OCAMLRUN_SCRIPT;
  for (int i = 1; i < argc; i++) args[i + 1] = argv[i];
  args[argc + 1] = NULL;
  execv("/bin/sh", args);
  perror("ocamlrun: /bin/sh");
  return 127;
}
EOF
  "${CC:-cc}" -O2 -DOCAMLRUN_SCRIPT="\"$script\"" -o "$prefix/bin/ocamlrun" "$src/ocamlrun.c" \
    || { echo "install-launchers: cannot compile the native ocamlrun launcher (a C compiler is needed)" >&2; exit 1; }
  rm -rf "$src"
fi
ln -s ocamlrun "$prefix/bin/ocamlrun-$runtime_id"
ln -s ocamlrun "$prefix/bin/$target-ocamlrun-$runtime_id"

cp "$here"/ocaml-*/ocamlyacc.wasm "$prefix/libexec/ocamlyacc.wasm"
cat > "$prefix/bin/ocamlyacc" <<EOF
#!/bin/sh
# ocamlyacc for OCaml $version: the distribution's yacc/ sources compiled to WebAssembly (WASI),
# run on the JVM by ocaml4j.
exec "\${OCAMLJ:-$root/bin/ocamlj}" --wasi "$prefix/libexec/ocamlyacc.wasm" "\$@"
EOF
chmod +x "$prefix/bin/ocamlyacc"
