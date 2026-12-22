#!/usr/bin/env bash
# Run upstream tests as bytecode while keeping the opam build tools native.
# Usage: tests/compat/suites.sh [package...]
# The selected switch needs the compatibility packages and their test dependencies.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
source "$root/env.sh"
sw="${OCAMLJ_SUITES_SWITCH:-ocamlj-compat}"
work="$(mktemp -d "${TMPDIR:-/tmp}/ocamlj-suites.XXXXXX")"
pre="$(opam var --switch="$sw" prefix)"
in_switch() { opam exec --switch="$sw" -- "$@"; }
if [[ "$(in_switch ocamlc -version)" != 5.5.2 ]]; then
  echo "The upstream suites require OCaml 5.5.2 in $sw" >&2
  exit 2
fi
export OUNIT_RUNNER=sequential OCAMLJ_HEAP="${OCAMLJ_HEAP:-1g}"
export CAML_LD_LIBRARY_PATH="$pre/lib/stublibs"
export OCAMLJ_SUITE_ROOT="$root"
runner="$work/run-bytecode"
cat > "$runner" <<'RUNNER'
#!/usr/bin/env bash
set -euo pipefail
ulimit -c 0
while [[ "${1:-}" == -I ]]; do
  CAML_LD_LIBRARY_PATH="$2:$CAML_LD_LIBRARY_PATH"
  shift 2
done
# Put the upstream build's unmodified stub libraries before installed ones.
CAML_LD_LIBRARY_PATH="$OCAMLJ_SUITE_SOURCE/tests:$OCAMLJ_SUITE_SOURCE/src:$OCAMLJ_SUITE_SOURCE:$CAML_LD_LIBRARY_PATH"
while IFS= read -r dir; do
  CAML_LD_LIBRARY_PATH="$dir:$CAML_LD_LIBRARY_PATH"
done < <(find "$OCAMLJ_SUITE_SOURCE/_build/default" -name 'dll*.so' 2>/dev/null | sed 's|/[^/]*$||' | sort -u)   # (BSD find has no -printf)
export CAML_LD_LIBRARY_PATH
printf '%s\n' "$1" >> "$OCAMLJ_SUITE_SOURCE/.ocamlj-tests-run"
exec "$OCAMLJ_SUITE_ROOT/scripts/capped.sh" -m 4G -t "${OCAMLJ_SUITES_TIMEOUT:-600}" "$OCAMLJ_SUITE_ROOT/bin/ocamlj" "$@"
RUNNER
chmod +x "$runner"
export OCAMLJ_SUITE_RUNNER="$runner"

run_suite() (
  set -euo pipefail
  local pkg="$1" version="$2"
  cd "$work"
  opam source --switch="$sw" "$pkg.$version" --dir "$pkg"
  cd "$pkg"
  export OCAMLJ_SUITE_SOURCE="$PWD"
  case "$pkg" in
    camlzip)
      in_switch make allbyt
      cd test
      export CAML_LD_LIBRARY_PATH="..:$CAML_LD_LIBRARY_PATH"
      for name in testzlib minizip minigzip; do
        in_switch ocamlfind ocamlc -g -package unix -linkpkg -I .. ../zip.cma -o "$name.bc" "$name.ml"
        printf '#!/bin/sh\nexec "%s" "%s/%s.bc" "$@"\n' "$runner" "$PWD" "$name" > "$name"
        chmod +x "$name"
      done
      for name in testzlib minizip minigzip; do sh "$name.run"; done
      ;;
    num)
      in_switch make NATIVE_COMPILER=false
      export CAML_LD_LIBRARY_PATH="$PWD/src:$CAML_LD_LIBRARY_PATH"
      in_switch make test NATIVE_COMPILER=false OCAMLRUN="$runner"
      ;;
    zarith)
      in_switch ./configure
      in_switch make HASOCAMLOPT=no HASDYNLINK=no
      export CAML_LD_LIBRARY_PATH="$PWD:$CAML_LD_LIBRARY_PATH"
      cd tests
      # The upstream rounding-mode helper needs a dynamically loaded bytecode stub.
      in_switch ocamlc -c setround.c
      in_switch ocamlmklib -o setround setround.o
      export CAML_LD_LIBRARY_PATH="$PWD:$CAML_LD_LIBRARY_PATH"
      for name in zq pi tofloat ofstring chi2 tst_extract intern; do
        flags=()
        [[ "$name" != tofloat ]] || flags=(-dllib -lsetround)
        in_switch ocamlc -g -I .. ../zarith.cma ${flags[@]+"${flags[@]}"} -o "$name.bc" "$name.ml"
        printf '#!/bin/sh\nexec "%s" "%s/%s.bc" "$@"\n' "$runner" "$PWD" "$name" > "$name.exe"
        chmod +x "$name.exe"
      done
      # The upstream recipes compare the original expected outputs.
      # (to a new file: GNU and BSD sed spell -i differently; "500 > suite.out", not "500>", which
      # bash, macOS's sh, reads as a redirection of file descriptor 500)
      sed -e 's/ \.\.\/zarith\.cmxa$//' \
        -e 's/@if ocamlrun -I \.\. /@if "$$OCAMLJ_SUITE_RUNNER" /' \
        -e 's/ | cmp -s \([^ ]*\) - / > suite.out \&\& cmp -s \1 suite.out /' Makefile > Makefile.ocamlj
      mv Makefile.ocamlj Makefile
      in_switch make test
      ;;
    base|core)
      # No upstream run is all green, even on ocamlrun (allocation tests that assume native
      # code, expectations written for native backtraces), so the bar is ocamlrun's result:
      # the same failing tests and the same expect-test corrections.
      local base_source="$PWD" suite="$work/$pkg-suite"
      if [[ "$pkg" == core ]]; then
        base_source="$work/core-base"
        opam source --switch="$sw" "base.$(opam list --switch="$sw" --installed --short --columns=version base)" --dir "$base_source"
      fi
      mkdir "$suite"
      python3 "$here/suite-bytecode.py" "$pkg" "$runner" "$suite" "$base_source"
      export OCAMLJ_SUITE_SOURCE="$suite"
      cd "$suite"
      in_switch dune build test/suite.bc --profile release -j "${OCAMLJ_SUITES_JOBS:-2}"
      cd _build/default/test
      shopt -s nullglob
      local args=(inline-test-runner "${pkg}_test" -source-tree-root .. -diff-cmd - -show-counts)
      local status=0
      CAML_LD_LIBRARY_PATH="$PWD/../am_testing:$CAML_LD_LIBRARY_PATH" \
        "$root/scripts/capped.sh" -m 8G -t 3600 "$pre/bin/ocamlrun" ./suite.bc "${args[@]}" > ocamlrun.out 2>&1 || status=$?
      (( status <= 2 )) || { cat ocamlrun.out; exit 1; } # 2: tests failed
      mkdir ocamlrun
      for f in *.corrected; do mv "$f" ocamlrun/; done
      status=0
      OCAMLJ_SUITES_TIMEOUT=3600 "$runner" ./suite.bc "${args[@]}" > ocamlj.out 2>&1 || status=$?
      (( status <= 2 )) || { cat ocamlj.out; exit 1; }
      tail -1 ocamlrun.out
      diff <(grep -E ' is false\.| threw|^FAILED' ocamlrun.out | sort) <(grep -E ' is false\.| threw|^FAILED' ocamlj.out | sort)
      local same=0
      for f in ocamlrun/*.corrected; do
        diff "$f" "$(basename "$f")"
        same=$((same + 1))
      done
      [[ -z "$(comm -13 <(ls ocamlrun) <(ls *.corrected))" ]]
      echo "ocamlj: same results as ocamlrun, $same expect-test files identical"
      ;;
    sqlite3)
      python3 "$here/suite-bytecode.py" "$pkg" "$runner"
      in_switch dune build @runtest-jvm --profile release -j "${OCAMLJ_SUITES_JOBS:-2}" > suite.log 2>&1 || {
        cat suite.log
        exit 1
      }
      cat suite.log
      awk '/^[1-9][0-9]* tests ran/ { runs++ } END { exit runs != 3 }' suite.log
      ;;
    cstruct)
      python3 "$here/suite-bytecode.py" "$pkg" "$runner"
      in_switch dune runtest lib_test fuzz --profile release -j "${OCAMLJ_SUITES_JOBS:-2}"
      ;;
    digestif)
      python3 "$here/suite-bytecode.py" "$pkg" "$runner"
      in_switch dune runtest test/c test/conv --profile release -j "${OCAMLJ_SUITES_JOBS:-2}"
      ;;
    *)
      python3 "$here/suite-bytecode.py" "$pkg" "$runner"
      in_switch dune runtest --profile release -j "${OCAMLJ_SUITES_JOBS:-2}"
      ;;
  esac
  if [[ ! -s "$OCAMLJ_SUITE_SOURCE/.ocamlj-tests-run" ]]; then
    echo "No upstream test executable was launched on ocamlj" >&2
    exit 1
  fi
)

packages=("$@")
if (( ${#packages[@]} == 0 )); then
  packages=(zarith bigstringaf angstrom uri digestif pcre2 camlzip sqlite3 cstruct ctypes-foreign num)
fi
rows=()
failed=0
for pkg in "${packages[@]}"; do
  version="$(opam list --switch="$sw" --installed --short --columns=version "$pkg" | head -1)" || version=
  log="$work/$pkg.log"
  echo "== $pkg ${version:-uninstalled} ($log)"
  if [[ -z "$version" ]]; then
    rows+=("| $pkg | — | Package missing from $sw |")
    failed=$((failed + 1))
    continue
  fi
  # A child shell preserves errexit even when its status is collected below.
  run_suite "$pkg" "$version" >"$log" 2>&1 &
  suite_pid=$!
  if wait "$suite_pid"; then
    rows+=("| $pkg | $version | Pass |")
  else
    rows+=("| $pkg | $version | Fail |")
    failed=$((failed + 1))
  fi
done
if (( $# == 0 )); then
  {
    echo "# Upstream opam test suites on ocaml4j"
    echo
    echo "Run on $(date -u +%Y-%m-%d) with \`tests/compat/suites.sh\` in switch \`$sw\`."
    echo "Test executables run as bytecode on the JVM using the packages' unmodified C stubs."
    echo
    echo "| Package | Version | Result |"
    echo "|---|---|---|"
    printf '%s\n' "${rows[@]}"
  } > "$here/SUITES.md"
fi
printf '%s\n' "${rows[@]}"
echo "Logs and sources in $work"
(( failed == 0 ))
