#!/usr/bin/env bash
# Exercise a packaged SDK from an independent installation and working directory.
set -euo pipefail
archive=$(cd "$(dirname "$1")" && pwd)/$(basename "$1")
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
mkdir "$scratch/extract" "$scratch/work"
tar -xzf "$archive" -C "$scratch/extract"
mv "$scratch"/extract/* "$scratch/installed-sdk"
sdk="$scratch/installed-sdk"
cap="$sdk/scripts/capped.sh"
export PATH="$sdk/bin:$PATH"
export OCAMLJ_TOOL_JAVA_OPTS="-Duser.home=$scratch/java-home"
cd "$scratch/work"

cat > hello.ml <<'EOF'
let () = print_endline "hello from the ocaml4j SDK"
EOF
"$cap" -m 4G -t 300 ocamljc hello.ml -o hello
test "$("$cap" -m 4G -t 300 hello/run)" = "hello from the ocaml4j SDK"
"$cap" -m 4G -t 300 ocamlj ocamlc hello.ml -o hello.byte
test "$("$cap" -m 4G -t 300 ocamlj hello.byte)" = "hello from the ocaml4j SDK"

# The same installation packages an application and an OCaml library with a Java facade.
"$cap" -m 6G -t 600 ocamlj new smoke
cd smoke
"$cap" -m 6G -t 600 ocamlj run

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

cd "$scratch/work"
mkdir -p library/src
cd library
cat > dune-project <<'EOF'
(lang dune 3.0)
EOF
cat > src/dune <<'EOF'
(library (name arithmetic))
EOF
cat > src/arithmetic.ml <<'EOF'
let twice n = n * 2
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
"$cap" -m 6G -t 600 ocamlj lib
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
