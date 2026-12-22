#!/usr/bin/env bash
# After building the tool, ocamljc and jstd, exercise the project cache in isolation.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"
export XDG_CACHE_HOME="$work/cache"
cp="$root/tool/target/classes:$root/tool/target/lib/*"
cat > Build.java <<'JAVA'
package org.ocaml4j.tool;
import java.nio.file.*;
public class Build {
    public static void main(String[] args) throws Exception {
        Path root = Path.of("").toRealPath();
        var project = Project.bare(root, args[0]);
        long start = System.nanoTime();
        var program = Compiled.compile(project, root.resolve(args[2]));
        if (System.getenv("OCAMLJ_BENCH_INCREMENTAL") != null) {
            System.out.printf(java.util.Locale.ROOT, "%s %.3f ms%n", args[1], (System.nanoTime() - start) / 1e6);
        }
        Files.writeString(Path.of("classpath"), String.join(java.io.File.pathSeparator,
                program.classpath().stream().map(Path::toString).toList()));
        Files.writeString(Path.of("main-dir"), program.mainClasses().toString());
    }
}
JAVA
javac -cp "$cp" -d . Build.java
switch=$(opam switch show)
build() {
    java -Docamlj.home="$root" -Docamlj.sdk=true -cp ".:$cp" org.ocaml4j.tool.Build "$switch" "$2" "${3:-app.bc}"
    actual=$(java --enable-native-access=ALL-UNNAMED --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED \
        --sun-misc-unsafe-memory-access=allow -cp "$(cat classpath)" Main)
    [[ "$actual" == "$1" ]] || { echo "Expected $1, got $actual"; exit 1; }
}
echo 'val value : int' > a.mli
echo 'let value = 1' > a.ml
echo 'let value = 20' > b.ml
echo 'let value = A.value + 1' > c.ml
echo 'let () = print_int (B.value + C.value)' > app.ml
ocamlc -bin-annot -o app.bc a.mli a.ml b.ml c.ml app.ml
build 22 empty-cache
main=$(cat main-dir)
ln "$main/Main.class" original.class
touch -t 200001010000 original.class
cp "$main/ocaml/global-map" original.map
cp classpath original.cp
build 22 no-op
cmp original.cp classpath
echo 'let value = 3' > a.ml
ocamlc -bin-annot -c a.ml
ocamlc -o app.bc a.cmo b.cmo c.cmo app.cmo
build 24 dependency-edit
python3 - <<'PY'
import os, pathlib
def units(file):
    paths = pathlib.Path(file).read_text().split(os.pathsep)
    return {p.parent.name.split('-')[0]:p for p in map(pathlib.Path,paths) if (p.parent/'ok').exists()}
before, after = units('original.cp'), units('classpath')
assert {k for k in before if before[k]!=after[k]} == {'A','C','App'}, (before,after)
assert before['B']==after['B']
assert pathlib.Path('original.class').stat().st_mtime < 1_000_000_000
PY
[[ "$main/Main.class" -ef original.class ]]
if cmp -s original.map "$main/ocaml/global-map"; then
    echo "Dynlink checksums did not change" >&2
    exit 1
fi
cp "$main/ocaml/global-map" incremental.map
# The same typed trees in an empty cache must produce the same Dynlink map.
XDG_CACHE_HOME="$work/clean" build 24 clean-reference
cmp incremental.map "$main/ocaml/global-map"
# An edit that leaves A's .cmi and .cmx as they were: C and App come from the cache.
cp classpath before-cutoff.cp
printf '(* a comment *)\nlet value = 3\n' > a.ml
ocamlc -bin-annot -c a.ml
ocamlc -o app.bc a.cmo b.cmo c.cmo app.cmo
build 24 interface-unchanged
python3 - <<'PY'
import os, pathlib
def units(file):
    paths = pathlib.Path(file).read_text().split(os.pathsep)
    return {p.parent.name.split('-')[0]:p.parent.name for p in map(pathlib.Path,paths) if (p.parent/'ok').exists()}
before, after = units('before-cutoff.cp'), units('classpath')
assert {k for k in before if before[k]!=after[k]} == {'A'}, (before,after)
PY
echo 'let () = print_string "extra"' > extra.ml
ocamlc -bin-annot -o app.bc extra.ml a.cmo b.cmo c.cmo app.cmo
build extra24 add-module
javap -classpath "$main" -c Main >init.txt   # the tool always uses the direct emitter
grep -q 'M_Extra.init' init.txt
test ! -e "$main/../Main.java"
echo 'let () = print_int (B.value + C.value + 1)' > app.ml
ocamlc -bin-annot -o app.bc extra.cmo a.cmo b.cmo c.cmo app.ml
build extra25 leaf-edit
# Dune places the executable's .cmts below its directory. A dependency
# moved to a sibling library must still be found after the local fast path.
mkdir -p _build/default/{src/.app.eobjs/byte,lib}
cp app.bc _build/default/src/
cp *.cmt *.cmi _build/default/src/.app.eobjs/byte/
build extra25 dune-local _build/default/src/app.bc
mv _build/default/src/.app.eobjs/byte/b.{cmt,cmi} _build/default/lib/
build extra25 dune-library _build/default/src/app.bc
echo "Incremental compilation passed"
