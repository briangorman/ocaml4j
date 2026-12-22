#!/usr/bin/env bash
# Build the private compiler and closed-world probes outside the working tree.
set -eo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../../.."
source env.sh
work=$(mktemp -d)
echo "Havlak workspace $work"
src=toolchain/target/build/ocaml-5.5.2
test -f "$src/compilerlibs/ocamlcommon.cma"
test "$(ocamlc -version)" = 5.5.2
test -f backend/_build/awfy/peers.cp
(cd backend && dune build)
cp backend/{ocamljc,jvm_java,vector_opt,option_opt}.ml "$here/Kernels.java" "$work/"
cp -a "$src" "$work/ocaml"
(
  cd "$work"
  patch -p1 < "$here/fork.patch"
  # Only the private copy uses the installed runtime to rebuild compiler-libs.
  cp --remove-destination "$(command -v ocamlrun)" ocaml/boot/ocamlrun
  make -C ocaml -j3 compilerlibs/ocamlcommon.cma compilerlibs/ocamlmiddleend.cma
  inc=()
  for dir in utils parsing typing file_formats bytecomp lambda middle_end middle_end/closure \
    middle_end/flambda middle_end/flambda/base_types asmcomp driver; do
    inc+=(-I "ocaml/$dir")
  done
  ocamlc "${inc[@]}" -w -a ocaml/compilerlibs/{ocamlcommon,ocamlmiddleend}.cma \
    jvm_java.ml option_opt.ml vector_opt.ml ocamljc.ml -o fork.exe
)
ln -s "$(backend/jstd.sh)" "$work/jstd-new"
units=(som benchmark bounce lists mandelbrot permute queens sieve storage towers nbody richards deltablue json_data json cd havlak harness)
files=()
for u in "${units[@]}"; do files+=("backend/bench/awfy/ocaml/$u.ml"); done
compile() {
  backend/jc.sh "$work/jstd-new" "$work/$1" "${files[@]}" 2>"$work/$1.facts" || {
    tail "$work/$1.facts" >&2
    exit 1
  }
}
compile stock
OCAMLJC_FLAGS='-jvm-emitter java' compile original
export OCAMLJC="$work/fork.exe"
compile fork
export HAVLAK_READS=1
compile typed
OCAMLJC_FLAGS='-jvm-emitter java' compile java
test "$(grep -c 'Rt.arrayGet(' "$work/original/M_Havlak.java")" = 11
test "$(grep -c 'Rt.arrayGet(' "$work/java/M_Havlak.java")" = 0
python3 "$here/variants.py" "$work" j v d r vdr vdrb vdrx
javac -d "$work" backend/bench/EmitterProbe.java
mkdir -p "$work/scala/classes"
cp -r backend/_build/awfy/scala/awfy "$work/scala/classes/"
echo 'public class Main { public static void main(String[] args) { awfy.Harness.main(args); } }' > "$work/scala/Main.java"
javac -cp "$work/scala/classes:$(cat backend/_build/awfy/peers.cp)" -d "$work/scala/classes" "$work/scala/Main.java"

# Can unmodified compiler-libs recover the same call-site types?
mkdir "$work/control"
cp backend/{ocamljc,jvm_java,vector_opt,option_opt}.ml "$work/control/"
(
  cd "$work/control"
  patch -p1 < "$here/control.patch"
  ocamlc -I +compiler-libs -w -a ocamlcommon.cma ocamlmiddleend.cma \
    jvm_java.ml option_opt.ml vector_opt.ml ocamljc.ml -o ../control.exe
)
export OCAMLJC="$work/control.exe"
compile no-debug
OCAMLJC_FLAGS=-g compile control-g
test "$(grep -c '^camlHavlak.*missing' "$work/no-debug.facts")" = 11
test "$(grep -Ec '^camlHavlak.*Som\.(Vector|Set)\.t' "$work/control-g.facts")" = 11
echo "Built probes in $work"
