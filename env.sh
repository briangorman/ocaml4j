# Source this file to put the project toolchain on PATH.
# The JDK and Maven below are the development machine's; where they are not installed (CI runners,
# other machines), the JDK, Maven and OCaml already on PATH are kept.
jdk="$HOME/.local/opt/graalvm-community-openjdk-25.0.2+10.1"
# the macOS archive keeps the JDK under Contents/Home
[ ! -d "$jdk/Contents/Home" ] || jdk="$jdk/Contents/Home"
if [ -x "$jdk/bin/java" ]; then
  export JAVA_HOME="$jdk"
  export PATH="$JAVA_HOME/bin:$PATH"
fi
[ ! -d "$HOME/.local/opt/apache-maven-3.9.11/bin" ] || export PATH="$HOME/.local/opt/apache-maven-3.9.11/bin:$PATH"
unset jdk
eval "$(opam env --switch=5.5.2 --set-switch 2>/dev/null)"
