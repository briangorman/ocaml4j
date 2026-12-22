package org.ocaml4j.tool;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.ocaml4j.core.BytecodeFile;
import org.ocaml4j.core.Instructions;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Primitives;

/**
 * c-libs = "java": opam packages' C primitives
 * implemented by Java stubs that the user writes, as in js_of_ocaml.
 *
 * <p>Stubs are Java sources under stubs/: static methods annotated {@code @Primitive("name")}.
 * Other Java classes of the project (classes the OCaml code calls, such as a serializable Spark
 * function) go under java/: they are compiled with the stubs and put on the same class path, but
 * are not listed as stubs.
 * They are compiled to target/stubs-classes, listed in META-INF/ocamlj/stubs.txt (which the
 * runtime reads), put on the class path of run/test and into jars. Libraries replaced by Java
 * stubs are not loaded, bundled or locked. `ocamlj build` reports primitives without a stub;
 * `ocamlj stubs` writes skeletons for them.
 */
final class JavaStubs {
    private JavaStubs() {}

    static final String SOURCES = "stubs";
    /** The project's other Java sources. */
    static final String JAVA_SOURCES = "java";

    static Path classesDir(Project p) {
        return p.targetDir().resolve("stubs-classes");
    }

    static boolean allJava(Project p) {
        return p.cLibs.equals("java");
    }

    /** Stub libraries (dllzarith, ...) whose primitives come from Java stubs, by per-package override. */
    static Set<String> replacedLibraries(Project p) {
        Set<String> out = new TreeSet<>();
        Set<String> javaPackages = new TreeSet<>();
        for (var e : p.cLibsOverrides.entrySet()) if (e.getValue().equals("java")) javaPackages.add(e.getKey());
        if (javaPackages.isEmpty()) return out;
        Path stublibs = Opam.stublibs(p.opamSwitch);
        try (Stream<Path> files = Files.list(stublibs)) {
            for (Path owner : files.filter(f -> f.toString().endsWith(".so.owner")).toList()) {
                if (javaPackages.contains(Files.readString(owner).strip())) {
                    String f = owner.getFileName().toString();
                    out.add(f.substring(0, f.length() - ".so.owner".length()));
                }
            }
        } catch (IOException e) {
            throw new ToolException("cannot read " + stublibs + ": " + e.getMessage());
        }
        return out;
    }

    /** Whether a program's stub library is replaced by Java stubs in this project. */
    static boolean replaced(Project p, String library) {
        return allJava(p) || replacedLibraries(p).contains(library.replace(".so", ""));
    }

    static boolean used(Project p) {
        return allJava(p) || !replacedLibraries(p).isEmpty();
    }

    /** System properties telling the runtime which C libraries Java stubs replace (core CLibs). */
    static Map<String, String> runtimeProperties(Project p) {
        Map<String, String> m = new LinkedHashMap<>();
        if (allJava(p)) m.put("ocamlj.cLibs", "java");
        Set<String> libs = replacedLibraries(p);
        if (!libs.isEmpty()) m.put("ocamlj.javaStubLibraries", String.join(",", libs));
        return m;
    }

    private static List<Path> sources(Project p, String dirName) throws IOException {
        Path dir = p.root.resolve(dirName);
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(f -> f.toString().endsWith(".java")).sorted().toList();
        }
    }

    private static final java.util.regex.Pattern PACKAGE =
            java.util.regex.Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");

    /** The top-level class a source file declares: its package and file name. */
    private static String className(Path source) throws IOException {
        String file = source.getFileName().toString();
        String simple = file.substring(0, file.length() - ".java".length());
        var m = PACKAGE.matcher(Files.readString(source));
        return m.find() ? m.group(1) + "." + simple : simple;
    }

    /** Compiles stubs/ and java/ (if present) against the runtime and Maven jars; returns the classes dir or null. */
    static Path compile(Project p, List<Path> mavenJars) throws IOException {
        List<Path> stubSources = sources(p, SOURCES);
        List<Path> srcs = new ArrayList<>(stubSources);
        srcs.addAll(sources(p, JAVA_SOURCES));
        Path out = classesDir(p);
        if (srcs.isEmpty()) return null;
        List<String> cp = new ArrayList<>();
        for (Path j : Home.runtimeJars()) cp.add(j.toString());
        for (Path j : mavenJars) cp.add(j.toString());
        // deps compiles before generating bindings (so that they cover these classes) and build
        // calls this again: skip javac when the sources and class path are unchanged
        StringBuilder stamp = new StringBuilder(String.join(java.io.File.pathSeparator, cp)).append('\n');
        for (Path s : srcs) stamp.append(s).append(' ').append(Files.getLastModifiedTime(s).toMillis()).append('\n');
        Path stampFile = out.resolve(".ocamlj-sources");
        if (Files.exists(stampFile) && Files.readString(stampFile).contentEquals(stamp)) return out;
        if (Files.exists(out)) {
            try (Stream<Path> s = Files.walk(out)) {
                for (Path f : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(f);
            }
        }
        Files.createDirectories(out);
        List<String> cmd = new ArrayList<>(List.of(Home.javac(), "-d", out.toString(), "-cp",
                String.join(java.io.File.pathSeparator, cp), "-encoding", "UTF-8"));
        for (Path s : srcs) cmd.add(s.toString());
        if (Exec.javacInherit(p.root, cmd) != 0) throw new ToolException("compiling the Java sources in " + SOURCES + "/ and "
                + JAVA_SOURCES + "/ failed");
        // only the stubs are listed for the runtime
        List<String> classes = new ArrayList<>();
        for (Path s : stubSources) classes.add(className(s));
        Path list = out.resolve(Primitives.STUB_LIST);
        Files.createDirectories(list.getParent());
        Files.writeString(list, "# Java stubs for C primitives (c-libs = \"java\"), generated by ocamlj\n"
                + String.join("\n", classes) + "\n");
        Files.writeString(stampFile, stamp);
        return out;
    }

    /** Primitive names implemented by the compiled stubs and by Maven stub artifacts. */
    static Set<String> provided(Path classes, List<Path> mavenJars) throws IOException {
        Set<String> names = new TreeSet<>();
        List<URL> urls = new ArrayList<>();
        if (classes != null) urls.add(classes.toUri().toURL());
        for (Path j : mavenJars) urls.add(j.toUri().toURL());
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new), JavaStubs.class.getClassLoader())) {
            var lists = loader.findResources(Primitives.STUB_LIST);
            while (lists.hasMoreElements()) {
                try (var in = lists.nextElement().openStream()) {
                    for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\\R")) {
                        String name = line.strip();
                        if (name.isEmpty() || name.startsWith("#")) continue;
                        Class<?> c = Class.forName(name, false, loader);
                        for (Method m : c.getDeclaredMethods()) {
                            Primitive a = m.getAnnotation(Primitive.class);
                            if (a != null) names.addAll(List.of(a.value()));
                        }
                    }
                }
            }
        } catch (ClassNotFoundException e) {
            throw new ToolException("a listed Java stub class is missing: " + e.getMessage());
        }
        return names;
    }

    /** Names a stub library defines (its exported symbols), for per-package replacement. */
    private static Set<String> exported(Path library) {
        List<String> cmd = org.ocaml4j.core.Platform.MACOS ? List.of("nm", "-gU", library.toString())
                : List.of("nm", "-D", "--defined-only", library.toString());
        Exec.Result r = Exec.capture(null, cmd);
        Set<String> out = new TreeSet<>();
        if (r.status() != 0) return out;
        for (String line : r.output().split("\\R")) {
            String[] f = line.trim().split("\\s+");
            if (f.length >= 3) out.add(f[2].startsWith("_") && org.ocaml4j.core.Platform.MACOS ? f[2].substring(1) : f[2]);
        }
        return out;
    }

    /** Primitives the programs call that nothing implements, with their arity. */
    static Map<String, Integer> missing(Project p, List<Path> programs, Path classes, List<Path> mavenJars)
            throws IOException {
        Set<String> have = new TreeSet<>(Primitives.advertisedNames());
        have.addAll(provided(classes, mavenJars));
        Set<String> replacedNames = null;
        if (!allJava(p)) {
            replacedNames = new TreeSet<>();
            for (String lib : replacedLibraries(p)) {
                Path f = Opam.stublibs(p.opamSwitch).resolve(lib + ".so");
                if (Files.exists(f)) replacedNames.addAll(exported(f));
            }
        }
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Path program : programs) {
            if (!Files.exists(program)) continue;
            BytecodeFile f = BytecodeFile.read(program);
            for (var e : Instructions.primitiveCalls(f.code(), f.primitives()).entrySet()) {
                if (have.contains(e.getKey())) continue;
                if (replacedNames != null && !replacedNames.contains(e.getKey())) continue;
                out.putIfAbsent(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    /** The warning printed by `ocamlj build`, as js_of_ocaml warns about missing primitives at link time. */
    static void report(Map<String, Integer> missing) {
        if (missing.isEmpty()) return;
        StringBuilder sb = new StringBuilder("warning: " + missing.size()
                + " primitive(s) have no Java stub (c-libs = java); calling one raises Failure:");
        for (var e : missing.entrySet()) sb.append("\n  ").append(e.getKey()).append(" (arity ").append(e.getValue()).append(')');
        sb.append("\n  run 'ocamlj stubs' to write skeletons in " + SOURCES + "/");
        Log.info(sb.toString());
    }

    /** `ocamlj stubs`: skeletons for the missing primitives in stubs/MissingStubs.java. */
    static Path writeSkeletons(Project p, Map<String, Integer> missing) throws IOException {
        Path dir = Files.createDirectories(p.root.resolve(SOURCES));
        Path file = dir.resolve("MissingStubs.java");
        if (Files.exists(file)) file = dir.resolve("MissingStubs.java.new");
        StringBuilder sb = new StringBuilder("""
                package stubs;

                import org.ocaml4j.core.MlError;
                import org.ocaml4j.core.Primitive;

                /**
                 * Java implementations of C primitives (c-libs = "java"), generated by `ocamlj stubs`.
                 * Arguments and results are OCaml values: Long (int), Double (float), MlString (string/bytes),
                 * Block, FloatBlock, Custom subclasses for C data; take an OCamlRuntime first parameter for
                 * callbacks. A stub that throws MlError.failure raises Failure in OCaml.
                 */
                public final class MissingStubs {
                    private MissingStubs() {}
                """);
        for (var e : missing.entrySet()) {
            String name = e.getKey();
            sb.append("\n    @Primitive(\"").append(name).append("\")\n    public static Object ")
                    .append(javaIdentifier(name)).append('(');
            for (int i = 0; i < e.getValue(); i++) sb.append(i > 0 ? ", " : "").append("Object a").append(i);
            sb.append(") {\n        throw MlError.failure(\"").append(name).append(": Java stub not written yet\");\n    }\n");
        }
        sb.append("}\n");
        Files.writeString(file, sb.toString());
        return file;
    }

    private static String javaIdentifier(String name) {
        String s = name.replaceAll("[^A-Za-z0-9_$]", "_");
        return Character.isJavaIdentifierStart(s.charAt(0)) ? s : "_" + s;
    }
}
