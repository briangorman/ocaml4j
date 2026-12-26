#!/usr/bin/env bash
# Exercise a packaged SDK from an independent installation and working directory.
set -euo pipefail
archive=$(cd "$(dirname "$1")" && pwd)/$(basename "$1")
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
export XDG_CACHE_HOME="$scratch/cache"
mkdir "$scratch/extract" "$scratch/work"
if [[ "$archive" == *.jar ]]; then
    cap=$(cd "$(dirname "$0")/../scripts" && pwd)/capped.sh
    jdk_bin=$(dirname "$(command -v javac)")
    run_sdk() {
        "$cap" -m 6G -t 600 env PATH="$jdk_bin" java -Duser.home="$scratch/java-home" -jar "$archive" "$@"
    }
else
    tar -xzf "$archive" -C "$scratch/extract"
    mv "$scratch"/extract/* "$scratch/installed-sdk"
    sdk="$scratch/installed-sdk"
    cap="$sdk/scripts/capped.sh"
    export PATH="$sdk/bin:$PATH"
fi
# An SDK must work even on a release builder with an active switch.
unset OCAMLJ_OPAM_SWITCH OCAMLJ_TOOLCHAIN OCAMLJ_OCAMLC OPAM_SWITCH_PREFIX OCAMLLIB OCAMLPATH CAML_LD_LIBRARY_PATH
mkdir "$scratch/guard"
cat > "$scratch/guard/opam" <<'EOF'
#!/bin/sh
touch "$OCAMLJ_OPAM_ATTEMPT"
exit 127
EOF
chmod +x "$scratch/guard/opam"
export OCAMLJ_OPAM_ATTEMPT="$scratch/opam-called"
export PATH="$scratch/guard:$PATH"
export OCAMLJ_TOOL_JAVA_OPTS="-Duser.home=$scratch/java-home"
cd "$scratch/work"

cat > hello.ml <<'EOF'
let () = print_endline "hello from the ocaml4j SDK"
EOF
if [[ "$archive" == *.jar ]]; then
    run_sdk compile hello.ml -o hello
    test "$(run_sdk run hello)" = "hello from the ocaml4j SDK"
    test "$(run_sdk run hello.ml)" = "hello from the ocaml4j SDK"
    run_sdk ocamlc hello.ml -o hello.byte
    test "$(run_sdk ocamlrun hello.byte)" = "hello from the ocaml4j SDK"
    sdk=$(echo "$scratch"/java-home/.cache/ocaml4j/sdk/*)
    test -f "$sdk/backend/_build/selfhost/ocamljc.jar"
    test ! -e "$sdk/backend/_build/default/ocamljc.exe"
    test ! -e "$sdk/toolchain/bin"
    # Inspect nested runtime jars as well as extracted files.
    for jar in "$sdk"/launcher/target/lib/{ocaml4j-core,aircompressor}*.jar; do
        jar tf "$jar" > entries
        if grep -Eq '[.](so|dylib|dll)$' entries; then
            echo "unexpected native code in $jar" >&2
            exit 1
        fi
    done
    test -z "$(find "$sdk" -name '*.so' -o -name '*.dylib' -o -name dune)"
else
    "$cap" -m 4G -t 300 ocamljc hello.ml -o hello
    test "$("$cap" -m 4G -t 300 hello/run)" = "hello from the ocaml4j SDK"
    "$cap" -m 4G -t 300 ocamlj ocamlc hello.ml -o hello.byte
    test "$("$cap" -m 4G -t 300 ocamlj hello.byte)" = "hello from the ocaml4j SDK"
fi

# Application projects use Dune. Both SDK variants support direct libraries.
test_application() {
"$cap" -m 6G -t 600 ocamlj new smoke
cd smoke
"$cap" -m 6G -t 600 ocamlj run
OCAMLJ_BACKEND=interpreter "$cap" -m 6G -t 600 ocamlj run
"$cap" -m 6G -t 600 ocamlj test

# Two Maven coordinates can resolve to jars with the same basename. Both
# must survive the copy into target/lib, under different manifest entries.
for group in first second; do
    artifact="$scratch/java-home/.m2/repository/sdk/$group/shared/0.0.1"
    mkdir -p "$artifact"
    printf '%s\n' "$group" > marker
    jar --create --file "$artifact/shared-0.0.1.jar" marker
    cat > "$artifact/shared-0.0.1.pom" <<EOF
<project>
  <modelVersion>4.0.0</modelVersion>
  <groupId>sdk.$group</groupId><artifactId>shared</artifactId><version>0.0.1</version>
</project>
EOF
done
sed '/^\[maven\]$/a\
"sdk.first:shared" = "0.0.1"\
"sdk.second:shared" = "0.0.1"
' ocamlj.toml > ocamlj-with-dependencies.toml
mv ocamlj-with-dependencies.toml ocamlj.toml
"$cap" -m 6G -t 600 ocamlj jar
cmp "$scratch/java-home/.m2/repository/sdk/first/shared/0.0.1/shared-0.0.1.jar" target/lib/shared-0.0.1.jar
cmp "$scratch/java-home/.m2/repository/sdk/second/shared/0.0.1/shared-0.0.1.jar" target/lib/2-shared-0.0.1.jar
"$cap" -m 4G -t 300 java -Xmx2g -jar target/smoke-0.1.0.jar
"$cap" -m 6G -t 600 ocamlj uberjar
"$cap" -m 4G -t 300 java -Xmx2g -jar target/smoke-0.1.0-standalone.jar
for app in target/smoke-0.1.0{,-standalone}.jar; do
    jar tf "$app" > contents
    grep -Fxq 'M_Stdlib.class' contents
    if grep -Eq '^M_Dynlink([.$])' contents; then
        echo "unused Dynlink classes in $app" >&2
        exit 1
    fi
done
}

if [[ -x "$sdk/toolchain/bin/dune" ]]; then test_application; fi

cd "$scratch/work"
mkdir -p library/src
cd library
if [[ -x "$sdk/toolchain/bin/dune" ]]; then
    echo '(lang dune 3.0)' > dune-project
    echo '(library (name arithmetic))' > src/dune
fi
# Require dependency sorting and interface compilation in either mode.
echo 'let times n m = n * m' > src/multiply.ml
echo 'type t = int
val twice : int -> int' > src/arithmetic.mli
cat > src/arithmetic.ml <<'EOF'
type t = int
let twice n = Multiply.times n 2
EOF
cat > ocamlj.toml <<'EOF'
[project]
name = "sdk.smoke/arithmetic"
version = "0.0.1"

[library]
name = "arithmetic"

[java]
class = "sdk.smoke.Arithmetic"

[java.exports]
twice = { ocaml = "Arithmetic.twice", type = "int -> int" }
EOF
if [[ "$archive" == *.jar ]]; then
    run_sdk install .
else
    "$cap" -m 6G -t 600 ocamlj lib
fi
jar tf target/arithmetic-0.0.1.jar > contents
for file in arithmetic.cma arithmetic.mli; do
  grep -Fxq "ocaml/lib/arithmetic/$file" contents
done
if [[ ! -x "$sdk/toolchain/bin/dune" ]]; then
    for file in arithmetic.cmi arithmetic.cmt multiply.cmi; do
        grep -Fxq "ocaml/lib/arithmetic/$file" contents
    done
fi
cat > Consumer.java <<'EOF'
class Consumer {
    public static void main(String[] args) {
        if (sdk.smoke.Arithmetic.twice(21) != 42) throw new AssertionError();
    }
}
EOF
libs="target/arithmetic-0.0.1.jar:$sdk/launcher/target/lib/*"
"$cap" -m 4G -t 300 javac -cp "$libs" Consumer.java
"$cap" -m 4G -t 300 java -Xmx2g --enable-native-access=ALL-UNNAMED \
    --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED \
    --add-exports=java.base/jdk.internal.access=ALL-UNNAMED -cp ".:$libs" Consumer

if [[ "$archive" == *.jar ]]; then
    grep -Fq '/M_Stdlib.class' contents
    if grep -Eq '/M_Stdlib__Map([.$])' contents; then
        echo "unused Map classes in compiled library" >&2
        exit 1
    fi
    # The dependency sorts after its consumer. Resolve both the transitive
    # module and its type alias through the installed POM and OCaml metadata.
    cd "$scratch/work"
    mkdir -p adder/src answer/src
    echo 'let add (n : Arithmetic.t) = Arithmetic.twice n' > adder/src/adder.ml
    cat > adder/ocamlj.toml <<'EOF'
[project]
name = "sdk.smoke/adder"
version = "0.0.1"
[library]
name = "adder"
[maven]
"sdk.smoke:arithmetic" = "0.0.1"
EOF
    run_sdk install adder
    if grep -Fq 'ocaml4j-launcher' adder/target/adder-0.0.1.pom; then
        echo "OCaml-only library pulled in the interpreter" >&2
        exit 1
    fi
    cd answer
    echo 'let result (n : Arithmetic.t) = Adder.add n' > src/answer.ml
    cat > ocamlj.toml <<'EOF'
[project]
name = "sdk.smoke/answer"
version = "0.0.1"
[library]
name = "answer"
[maven]
"sdk.smoke:adder" = "0.0.1"
[java]
class = "sdk.smoke.Answer"
module = "Answer"
EOF
    run_sdk lib .
    cat > Check.java <<'EOF'
class Check {
    public static void main(String[] args) {
        if (sdk.smoke.Answer.result(21) != 42) throw new AssertionError();
    }
}
EOF
    libs="target/answer-0.0.1.jar:$sdk/launcher/target/lib/*"
    "$cap" -m 4G -t 300 javac -cp "$libs" Check.java
    "$cap" -m 4G -t 300 java -Xmx2g --enable-native-access=ALL-UNNAMED \
        --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED \
        --add-exports=java.base/jdk.internal.access=ALL-UNNAMED -cp ".:$libs" Check
    echo 'let twice n = n' > src/arithmetic.ml
    if run_sdk lib . > conflict.log 2>&1; then exit 1; fi
    grep -Fq 'Duplicate OCaml module Arithmetic' conflict.log

    # Dropping the direct dependency must remove it and its transitive modules.
    mv src/arithmetic.ml shadow.ml
    sed '/^"sdk.smoke:adder"/d' ocamlj.toml > without-deps.toml
    mv without-deps.toml ocamlj.toml
    if run_sdk lib . > missing.log 2>&1; then exit 1; fi
    grep -Fq 'Unbound module Arithmetic' missing.log
fi

if [[ -e "$OCAMLJ_OPAM_ATTEMPT" ]]; then echo "SDK unexpectedly invoked opam" >&2; exit 1; fi
