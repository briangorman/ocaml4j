#!/usr/bin/env bash
# Compiles OCaml's standard library and the unix, str, threads, runtime_events and dynlink libraries with ocamljc into DIR
# (.cmi, .cmx, .java). Prints the units in link order to DIR/stdlib.units.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(dirname "$here")
# a configured tree (configure generates stdlib/sys.ml, otherlibs/unix/unix.ml and dynlink's
# configuration): the toolchain build (M11), else an opam switch's compiler sources (the active
# switch's, ocamlj-5.5.2's or 5.5.2's) or OCAML_SOURCES (`opam source ocaml-compiler.5.5.2`, for
# switches installed without their sources) if configured there, else a configured copy of them
configured() { [ -f "$1/stdlib/sys.ml" ] && [ -f "$1/otherlibs/dynlink/dynlink_config.ml" ]; }
src_tree=""
for t in "$root/toolchain/target/build/ocaml-5.5.2" \
         ${OPAM_SWITCH_PREFIX:+"$OPAM_SWITCH_PREFIX/.opam-switch/sources/ocaml-compiler.5.5.2"} \
         "$HOME/.opam/ocamlj-5.5.2/.opam-switch/sources/ocaml-compiler.5.5.2" \
         "$HOME/.opam/5.5.2/.opam-switch/sources/ocaml-compiler.5.5.2" \
         ${OCAML_SOURCES:+"$OCAML_SOURCES"}; do
  if configured "$t"; then src_tree=$t; break; fi
  if [ -z "${pristine:-}" ] && [ -f "$t/stdlib/sys.ml.in" ]; then pristine=$t; fi
done
if [ -z "$src_tree" ]; then
  src_tree=$here/_build/ocaml-src
  if ! configured "$src_tree"; then
    [ -n "${pristine:-}" ] || { echo "stdlib.sh: no OCaml 5.5.2 sources (an opam switch's or ocamlj toolchain bootstrap's)" >&2; exit 1; }
    echo "stdlib.sh: configuring a copy of $pristine in $src_tree (once)" >&2
    rm -rf "$src_tree" "$src_tree.tmp" && mkdir -p "$here/_build" && cp -R "$pristine" "$src_tree.tmp"
    (cd "$src_tree.tmp" && ./configure --disable-ocamldoc --disable-ocamltest >&2) \
      || { echo "stdlib.sh: configure failed in $src_tree.tmp" >&2; exit 1; }
    mv "$src_tree.tmp" "$src_tree"
  fi
fi
S=$src_tree/stdlib
if [ "${1:-}" = --source-dir ]; then
  printf '%s\n' "$S"
  exit
fi
out=$(mkdir -p "$1" && cd "$1" && pwd)
# OCAMLJC: an ocamljc build (default: this switch's); OCAMLJC_FLAGS: extra flags (-O3)
J=${OCAMLJC:-$here/_build/default/ocamljc.exe}
XF=${OCAMLJC_FLAGS:-}
"$here/prims.sh"
CAP=("$root/scripts/capped.sh" -m 4G -t 600)
# flags as stdlib/Makefile and stdlib/Compflags: the interfaces must have the CRCs of the switch's
# (-no-alias-deps and -principal change them), as programs typed by ocamlc link against them
read -r -a FL <<< "-nocwd -g $XF"
FL+=(-prims "$here/_build/prims.tsv" -nostdlib -w -a)
SFL="-strict-sequence -principal"
mkdir -p "$out"
mods="camlinternalFormatBasics stdlib either sys obj type atomic camlinternalLazy lazy seq option pair result bool char uchar list int array iarray bytes string unit marshal float int32 int64 nativeint lexing parsing repr set map stack queue buffer mutex condition semaphore camlinternalFormat printf arg printexc domain fun gc in_channel out_channel digest bigarray random hashtbl weak format scanf callback camlinternalOO oo camlinternalMod dynarray pqueue ephemeron filename complex arrayLabels listLabels bytesLabels stringLabels moreLabels stdLabels effect std_exit"
# per-file flags, as stdlib/Compflags: $1 module, $2 mli or ml
flags_for() {
  case $1:$2 in
    stdlib:*) echo "$SFL -nopervasives -no-alias-deps -pp" ;;
    camlinternalFormatBasics:*) echo "$SFL -nopervasives" ;;
    *Labels:mli) echo "$SFL -pp" ;;
    *Labels:ml|float:ml) echo "$SFL -nolabels -no-alias-deps" ;;
    oo:mli) echo "-strict-sequence -no-principal" ;;
    *) echo "$SFL" ;;
  esac
}
capitalize() { printf '%s%s' "$(printf %s "${1:0:1}" | tr '[:lower:]' '[:upper:]')" "${1:1}"; }
prefix_for() {
  case $1 in
    stdlib|camlinternal*|std_exit) echo "$1" ;;
    *) echo "stdlib__$(capitalize "$1")" ;;
  esac
}
# -o applies to the next file. Other flags and the working directory are
# process-wide, so flush before either changes. Keep filenames relative for CRCs.
batch=()
batch_dir=""
batch_flags=""
flush_batch() {
  if [ "${#batch[@]}" -eq 0 ]; then return; fi
  local -a args
  read -r -a args <<< "$batch_flags"
  # The alias expander is always the final option and takes one shell command.
  if [[ "$batch_flags" == *-pp ]]; then args+=("awk -f '$S/expand_module_aliases.awk'"); fi
  (cd "$batch_dir" && "${CAP[@]}" "$J" -d "$out" "${FL[@]}" ${args[@]+"${args[@]}"} "${batch[@]}") || return 1
  batch=()
}
queue_file() {
  if [ "$1" != "$batch_dir" ] || [ "$2" != "$batch_flags" ]; then flush_batch || return 1; fi
  batch_dir=$1
  batch_flags=$2
  batch+=(-o "$3" "$4")
}

# OCaml 5.5.2 interface dependencies differ from link order. Schedule the
# formerly retried modules in later groups, keeping link order within each.
interfaces() {
  local early="" late="" channels="" m
  for m in $mods; do
    [ -f "$S/$m.mli" ] || continue
    case $m in
      in_channel|out_channel) channels="$channels $m" ;;
      obj|parsing|printexc|gc|bigarray|camlinternalOO|oo|camlinternalMod|effect) late="$late $m" ;;
      *) early="$early $m" ;;
    esac
  done
  for m in $early $late $channels; do
    queue_file "$S" "$(flags_for "$m" mli)" "$(prefix_for "$m")" "$m.mli" || return 1
  done
  flush_batch
}
if ! interfaces 2>"$out/interfaces.err"; then
  # A configured source tree can have different dependencies. Replay one
  # interface at a time, retrying only failures while still making progress.
  batch=()
  pending=$mods
  while [ -n "$pending" ]; do
    failed=""
    for m in $pending; do
      [ -f "$S/$m.mli" ] || continue
      queue_file "$S" "$(flags_for "$m" mli)" "$(prefix_for "$m")" "$m.mli"
      if ! flush_batch 2>"$out/$m.err"; then
        batch=()
        failed="$failed $m"
      fi
    done
    if [ "$pending" = "$failed" ]; then
      for m in $failed; do cat "$out/$m.err" >&2; done
      exit 1
    fi
    pending=$failed
  done
fi
units=()
for m in $mods; do
  # relative source names: backtraces print them as given (stdlib.ml), as ocamlopt's
  src_dir=$S
  if [ "$m" = scanf ]; then
    src_dir="$out/scanf-src"
    mkdir -p "$src_dir"
    patch -s -o "$src_dir/scanf.ml" "$S/scanf.ml" "$here/scanf.patch"
    # the interface next to it, so that the implementation is checked against the .cmi compiled
    # above (the switch's CRC) instead of writing one from the implementation
    cp "$S/scanf.mli" "$src_dir/scanf.mli"
  fi
  queue_file "$src_dir" "$(flags_for "$m" ml)" "$(prefix_for "$m")" "$m.ml"
  p=$(prefix_for $m)
  units+=("$(capitalize "$p")")
done
flush_batch
# the libraries distributed with the compiler: unix, str, threads, runtime_events (as otherlibs/*/Makefile)
O=$(dirname "$S")/otherlibs
# Each is compiled from where OCaml's build compiled it (in OCaml 5.5 always the library's
# directory): source locations are part of an interface's CRC, which must be the switch's.
for lib in unix:unix:dir:-nolabels unix:unixLabels:dir:-nolabels str:str:dir: systhreads:thread:dir: systhreads:event:dir: runtime_events:runtime_events:dir:; do
  IFS=: read -r dir m from lf <<<"$lib"
  if [ "$from" = root ]; then cd_to="$O/.."; src="otherlibs/$dir/$m"; else cd_to="$O/$dir"; src="$m"; fi
  pp=""; [ "$m" = unixLabels ] && pp=" -pp"
  queue_file "$cd_to" "$lf$pp" "$m" "$src.mli"
  queue_file "$cd_to" "$lf" "$m" "$src.ml"
  last=${units[${#units[@]}-1]}; unset "units[${#units[@]}-1]"
  units+=("$(capitalize "$m")" "$last")   # before Std_exit
done
# dynlink, its native flavour (natdynlink: plugins are jars of classes, core's compiled.NatDynlink).
# OCaml 5.4+ no longer packs compiler-libs modules into dynlink: it needs the configured
# dynlink_config.ml and the interfaces configure copies (dynlink_cmxs_format.mli, the platform
# interface), so this needs the configured toolchain tree. dynlink.mli is compiled from the tree
# root, as the switch's, for its CRC; the implementation next to a copy of it, so that it is
# checked against it.
DL=$O/dynlink; gen="$out/dynlink-src"
[ -f "$DL/dynlink_config.ml" ] && [ -f "$DL/dynlink_cmxs_format.mli" ] \
  || { echo "stdlib.sh: $DL is not configured (run ocamlj toolchain bootstrap)" >&2; exit 1; }
mkdir -p "$gen"
for f in dynlink_config.mli dynlink_config.ml dynlink_cmxs_format.mli dynlink_types.mli dynlink_types.ml \
         dynlink_platform_intf.mli dynlink_platform_intf.ml dynlink_common.mli dynlink_common.ml dynlink.mli; do
  queue_file "$O/.." "$SFL" "${f%.*}" "otherlibs/dynlink/$f"
done
flush_batch
cp "$DL/native/dynlink.ml" "$DL/dynlink.mli" "$gen/"
queue_file "$gen" "$SFL" dynlink dynlink.ml
flush_batch
last=${units[${#units[@]}-1]}; unset "units[${#units[@]}-1]"
units+=(Dynlink_config Dynlink_types Dynlink_platform_intf Dynlink_common Dynlink "$last")
(IFS=,; echo "${units[*]}") > "$out/stdlib.units"
find "$out" -name "*.err" -delete
